import Foundation
import CoreLocation

struct PendingDeliveryItem: Codable {
    let id: Int64
    let lat: Double
    let lon: Double
    let alt: Double
    let horizontalAccuracy: Double
    let verticalAccuracy: Double
    let course: Double
    let courseAccuracy: Double
    let speed: Double
    let speedAccuracy: Double
    let timestampMs: Int64
    let isMock: Bool
    let capturedAtMs: Int64
    var attempts: Int
    var quarantined: Bool
    let createdAtMs: Int64
}

private struct PendingDeliveryFileState: Codable {
    var items: [PendingDeliveryItem]
    var lastCapturedMs: Int64
    var lastDeliveredMs: Int64
}

final class PendingDeliveryStore {
    static let shared = PendingDeliveryStore()
    static let maxPendingRows = 2000
    static let maxQuarantinedRows = 500
    static let maxAttempts = 10
    static let ttlMs: Int64 = 48 * 3600 * 1000

    private static let counterKey = "com.icapps.blt.delivery_counter"
    private let queue = DispatchQueue(label: "com.icapps.blt.pending_delivery_store")
    private let userDefaults = UserDefaults(suiteName: "\(SwiftBackgroundLocationTrackerPlugin.identifier).userDefaults")!
    private var state: PendingDeliveryFileState
    private let fileURL: URL

    private init() {
        let appSupport = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first!
        try? FileManager.default.createDirectory(at: appSupport, withIntermediateDirectories: true)
        fileURL = appSupport.appendingPathComponent("blt_pending_deliveries.json")
        state = PendingDeliveryStore.loadFromDisk(fileURL: fileURL)
    }

    func insert(location: CLLocation, nowMs: Int64 = Int64(Date().timeIntervalSince1970 * 1000.0)) {
        queue.sync {
            let fixTimeMs = Int64(location.timestamp.timeIntervalSince1970 * 1000.0)
            let effectiveTimeMs = fixTimeMs > 0 ? fixTimeMs : nowMs

            var courseAcc: Double = -1.0
            if #available(iOS 13.4, *) {
                courseAcc = location.courseAccuracy
            }
            var isMock = false
            if #available(iOS 15.0, *) {
                isMock = location.sourceInformation?.isSimulatedBySoftware ?? false
            }

            let nextId = nextCounterValue()
            let item = PendingDeliveryItem(
                id: nextId,
                lat: location.coordinate.latitude,
                lon: location.coordinate.longitude,
                alt: location.altitude,
                horizontalAccuracy: location.horizontalAccuracy,
                verticalAccuracy: location.verticalAccuracy,
                course: location.course,
                courseAccuracy: courseAcc,
                speed: location.speed,
                speedAccuracy: location.speedAccuracy,
                timestampMs: effectiveTimeMs,
                isMock: isMock,
                capturedAtMs: effectiveTimeMs,
                attempts: 0,
                quarantined: false,
                createdAtMs: nowMs
            )

            state.items.append(item)
            if effectiveTimeMs > state.lastCapturedMs {
                state.lastCapturedMs = effectiveTimeMs
            }
            pruneAndCapLocked(nowMs: nowMs)
            persistLocked()
        }
    }

    func oldestPending() -> PendingDeliveryItem? {
        return queue.sync {
            return state.items.first(where: { !$0.quarantined })
        }
    }

    func ack(id: Int64, nowMs: Int64 = Int64(Date().timeIntervalSince1970 * 1000.0)) {
        queue.sync {
            let beforeCount = state.items.count
            state.items.removeAll(where: { $0.id == id })
            if state.items.count < beforeCount && nowMs > state.lastDeliveredMs {
                state.lastDeliveredMs = nowMs
            }
            persistLocked()
        }
    }

    func nack(id: Int64) {
        queue.sync {
            if let idx = state.items.firstIndex(where: { $0.id == id }) {
                state.items[idx].attempts += 1
                if state.items[idx].attempts >= PendingDeliveryStore.maxAttempts {
                    state.items[idx].quarantined = true
                }
                enforceQuarantineCapLocked()
                persistLocked()
            }
        }
    }

    func clearAll() {
        queue.sync {
            state.items.removeAll()
            persistLocked()
        }
    }

    func count() -> Int {
        return queue.sync {
            state.items.filter { !$0.quarantined }.count
        }
    }

    func countQuarantined() -> Int {
        return queue.sync {
            state.items.filter { $0.quarantined }.count
        }
    }

    func lastCapturedMs() -> Int64 {
        return queue.sync { state.lastCapturedMs }
    }

    func lastDeliveredMs() -> Int64 {
        return queue.sync { state.lastDeliveredMs }
    }

    private func nextCounterValue() -> Int64 {
        let current = (userDefaults.object(forKey: PendingDeliveryStore.counterKey) as? NSNumber)?.int64Value ?? 0
        let next = current + 1
        userDefaults.set(next, forKey: PendingDeliveryStore.counterKey)
        return next
    }

    private func pruneAndCapLocked(nowMs: Int64) {
        let cutoff = nowMs - PendingDeliveryStore.ttlMs
        state.items.removeAll(where: { $0.createdAtMs < cutoff })

        var pendingCount = state.items.filter { !$0.quarantined }.count
        while pendingCount > PendingDeliveryStore.maxPendingRows {
            if let idx = state.items.firstIndex(where: { !$0.quarantined }) {
                state.items.remove(at: idx)
                pendingCount -= 1
            } else {
                break
            }
        }
        enforceQuarantineCapLocked()
    }

    private func enforceQuarantineCapLocked() {
        var qCount = state.items.filter { $0.quarantined }.count
        while qCount > PendingDeliveryStore.maxQuarantinedRows {
            if let idx = state.items.firstIndex(where: { $0.quarantined }) {
                state.items.remove(at: idx)
                qCount -= 1
            } else {
                break
            }
        }
    }

    private func persistLocked() {
        do {
            let data = try JSONEncoder().encode(state)
            try data.write(to: fileURL, options: [.atomic])
            var resourceValues = URLResourceValues()
            resourceValues.isExcludedFromBackup = true
            var mutableUrl = fileURL
            try? mutableUrl.setResourceValues(resourceValues)
        } catch {
            CustomLogger.log(message: "PendingDeliveryStore persist failed: \(error.localizedDescription)")
        }
    }

    private static func loadFromDisk(fileURL: URL) -> PendingDeliveryFileState {
        guard let data = try? Data(contentsOf: fileURL),
              let decoded = try? JSONDecoder().decode(PendingDeliveryFileState.self, from: data) else {
            return PendingDeliveryFileState(items: [], lastCapturedMs: 0, lastDeliveredMs: 0)
        }
        return decoded
    }
}
