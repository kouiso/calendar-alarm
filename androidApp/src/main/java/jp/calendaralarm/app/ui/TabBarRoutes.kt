package jp.calendaralarm.app.ui

/** 下タブを出す経路。並びは帯の並び */
val TAB_ROUTES: List<String> = listOf("agenda", "alarms", "timer", "settings")

/** 下タブを出すか (#409)。null は最初の画面 agenda を積む前で、隠すと起動の時に中身が跳ねる */
fun showsTabBar(route: String?): Boolean = route == null || route in TAB_ROUTES
