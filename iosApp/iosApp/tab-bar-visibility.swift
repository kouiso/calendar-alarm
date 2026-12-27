import SwiftUI

/// 下タブと、その中の画面の間の窓口。押して出た画面は下タブを隠せる (#409)。隠したい画面が出ている間だけ id が入る
@Observable @MainActor
final class TabBarVisibility {
    private var hiders: Set<UUID> = []
    var isHidden: Bool { !hiders.isEmpty }
    func hide(_ id: UUID) { hiders.insert(id) }
    func show(_ id: UUID) { hiders.remove(id) }
    /// 選んであるタブをもう一度押した回数。変わったら、画面はトップへ戻る (#211)
    private(set) var reselectCount = 0
    func reselect() { reselectCount += 1 }
}

private struct HidesNightTabBar: ViewModifier {
    // NOTE: 下タブの外 (シートや試験) に置いた時は nil で、何もしない
    @Environment(TabBarVisibility.self) private var tabBar: TabBarVisibility?
    @State private var id = UUID()

    func body(content: Content) -> some View {
        content
            .onAppear { tabBar?.hide(id) }
            .onDisappear { tabBar?.show(id) }
    }
}

extension View {
    func hidesNightTabBar() -> some View { modifier(HidesNightTabBar()) }
}
