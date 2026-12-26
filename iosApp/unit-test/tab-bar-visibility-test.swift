import XCTest
import SwiftUI
@testable import iosApp

/// 下タブを隠す画面が出ている間だけ、帯が消える (#409)
@MainActor
final class TabBarVisibilityTests: XCTestCase {
    func testHiddenUntilEveryScreenIsGone() {
        let tabBar = TabBarVisibility()
        let (a, b) = (UUID(), UUID())
        XCTAssertFalse(tabBar.isHidden)
        tabBar.hide(a)
        tabBar.hide(b)
        XCTAssertTrue(tabBar.isHidden)
        tabBar.show(a)
        XCTAssertTrue(tabBar.isHidden)
        tabBar.show(b)
        XCTAssertFalse(tabBar.isHidden)
    }

    @Observable final class Route { var path: [Int] = [] }

    private struct Stack: View {
        @Bindable var route: Route
        var body: some View {
            NavigationStack(path: $route.path) {
                Text(verbatim: "root").navigationDestination(for: Int.self) { _ in
                    Text(verbatim: "pushed").hidesNightTabBar()
                }
            }
        }
    }

    func testPushHidesAndPopShows() async throws {
        let (tabBar, route) = (TabBarVisibility(), Route())
        let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let window = UIWindow(windowScene: scene)
        window.rootViewController = UIHostingController(rootView: Stack(route: route).environment(tabBar))
        window.makeKeyAndVisible()
        defer { window.isHidden = true }
        func settles(hidden: Bool) async throws -> Bool {
            for _ in 0..<50 where tabBar.isHidden != hidden { try await Task.sleep(nanoseconds: 100_000_000) }
            return tabBar.isHidden == hidden
        }
        try await Task.sleep(nanoseconds: 500_000_000)
        XCTAssertFalse(tabBar.isHidden)
        route.path = [1]
        let hidden = try await settles(hidden: true)
        XCTAssertTrue(hidden)
        route.path = []
        let shown = try await settles(hidden: false)
        XCTAssertTrue(shown)
    }
}
