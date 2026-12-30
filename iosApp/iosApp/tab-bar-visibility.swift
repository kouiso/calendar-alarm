import SwiftUI

/// 押して出た画面が下タブを隠すための窓口 (#409)。隠したい画面が出ている間だけ id が入る
@Observable @MainActor
final class TabBarVisibility {
    private var hiders: Set<UUID> = []
    var isHidden: Bool { !hiders.isEmpty }
    func hide(_ id: UUID) { hiders.insert(id) }
    func show(_ id: UUID) { hiders.remove(id) }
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
