import XCTest
import CoreLocation
@testable import background_location_tracker

final class PendingDeliveryStoreTests: XCTestCase {

    override func setUp() {
        super.setUp()
        PendingDeliveryStore.shared.clearAll()
    }

    override func tearDown() {
        PendingDeliveryStore.shared.clearAll()
        super.tearDown()
    }

    func testInsertAckNackQuarantineAndClearAll() {
        let store = PendingDeliveryStore.shared
        let nowMs: Int64 = 1_700_000_000_000
        let loc1 = CLLocation(
            coordinate: CLLocationCoordinate2D(latitude: 28.6139, longitude: 77.2090),
            altitude: 210,
            horizontalAccuracy: 10,
            verticalAccuracy: 5,
            timestamp: Date(timeIntervalSince1970: Double(nowMs) / 1000.0)
        )
        let loc2 = CLLocation(
            coordinate: CLLocationCoordinate2D(latitude: 28.6200, longitude: 77.2100),
            altitude: 215,
            horizontalAccuracy: 12,
            verticalAccuracy: 6,
            timestamp: Date(timeIntervalSince1970: Double(nowMs + 10_000) / 1000.0)
        )

        store.insert(location: loc1, nowMs: nowMs)
        store.insert(location: loc2, nowMs: nowMs + 10_000)
        XCTAssertEqual(store.count(), 2)
        XCTAssertEqual(store.lastCapturedMs(), nowMs + 10_000)

        guard let first = store.oldestPending() else {
            XCTFail("Expected pending item")
            return
        }
        store.ack(id: first.id, nowMs: nowMs + 20_000)
        XCTAssertEqual(store.count(), 1)
        XCTAssertEqual(store.lastDeliveredMs(), nowMs + 20_000)

        guard let second = store.oldestPending() else {
            XCTFail("Expected second pending item")
            return
        }
        for _ in 0..<PendingDeliveryStore.maxAttempts {
            store.nack(id: second.id)
        }
        XCTAssertEqual(store.count(), 0)
        XCTAssertEqual(store.countQuarantined(), 1)

        store.clearAll()
        XCTAssertEqual(store.count(), 0)
        XCTAssertEqual(store.countQuarantined(), 0)
    }
}
