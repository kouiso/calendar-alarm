package jp.calendaralarm.app

import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import org.robolectric.util.ReflectionHelpers

// ダイアログ (プラットフォームの別窓) の semantics を直接たどる道具。使う理由は NotificationRuleEditTest を参照

private fun windowViews(): List<View> {
    val wmg = Class.forName("android.view.WindowManagerGlobal").getMethod("getInstance").invoke(null)
    return ReflectionHelpers.getField<ArrayList<View>>(wmg, "mViews") ?: emptyList()
}

private fun semanticsRootsOf(view: View): List<SemanticsNode> {
    val out = mutableListOf<SemanticsNode>()
    fun walk(v: View) {
        if (v.javaClass.methods.any { it.name == "getSemanticsOwner" }) {
            // WHY: 窓に付く前と外れた後の Compose の画面は根の semantics を持たず、読むと落ちる
            if (!v.isAttachedToWindow) return
            val owner = v.javaClass.getMethod("getSemanticsOwner").invoke(v)
            val root = owner.javaClass.getMethod("getRootSemanticsNode").invoke(owner)
            if (root is SemanticsNode) out += root
        }
        if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
    }
    walk(view)
    return out
}

private fun SemanticsNode.withDescendants(): List<SemanticsNode> = listOf(this) + children.flatMap { it.withDescendants() }

/** 開いているダイアログ全部のノード (IsDialog の印はルートの子につく) */
internal fun dialogNodes(): List<SemanticsNode> =
    windowViews().flatMap(::semanticsRootsOf)
        .flatMap { it.withDescendants() }
        .filter { it.config.contains(SemanticsProperties.IsDialog) }
        .flatMap { it.withDescendants() }

internal fun nodeText(n: SemanticsNode): String =
    n.config.getOrNull(SemanticsProperties.EditableText)?.text
        ?: n.config.getOrNull(SemanticsProperties.Text)?.joinToString("\n") { it.text }
        ?: ""

private fun describeView(v: View, depth: Int): String {
    val has = v.javaClass.methods.any { it.name == "getSemanticsOwner" }
    val children = if (v is ViewGroup) (0 until v.childCount).map { describeView(v.getChildAt(it), depth + 1) } else emptyList()
    return (listOf("  ".repeat(depth) + v.javaClass.simpleName + "(hasOwner=$has)") + children).joinToString("\n")
}

internal fun findDialogNode(desc: String, pred: (SemanticsNode) -> Boolean): SemanticsNode =
    dialogNodes().firstOrNull(pred)
        ?: error(
            "ダイアログ内に見つからない: $desc\n" + windowViews().joinToString("\n") { describeView(it, 0) } +
                "\nnodes=${dialogNodes().map(::nodeText)}",
        )

/** ダイアログのノードの OnClick を直接呼ぶ (performClick は waitForIdle が詰まるので使えない) */
internal fun clickDialogNode(desc: String, pred: (SemanticsNode) -> Boolean) {
    val action = findDialogNode(desc, pred).config.getOrNull(SemanticsActions.OnClick)?.action
        ?: error("「$desc」に OnClick が無い")
    action()
}
