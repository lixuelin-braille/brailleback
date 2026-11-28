/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 */

package com.linxi.brailleback

import com.google.android.accessibility.braille.interfaces.ScreenReaderActionPerformer.ScreenReaderAction
import com.googlecode.eyesfree.braille.display.BrailleInputEvent
import com.linxi.brailleback.ime.DisplayEditNodeGate
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 点显器编辑类命令：映射表、聚焦门槛、接线顺序。
 *
 * 守四件用户按下去就能察觉的事：
 * 1) 「剪切」绝不能落到没聚焦的文本框上（窗口里恰好有个搜索框也不行）；
 * 2) 动作前先落定组合态，否则「全选」会吞掉用户刚打的那半格；
 * 3) 这类命令必须在「未知命令」之前被接住——以前正是在那里被吞掉的；
 * 4) 映射到的每个动作，宿主桥接里都得真的实现了，不能又造一批悬空命令。
 */
class DisplayEditCommandTest {

    // ---------------------------------------------------------------- 映射表

    @Test
    fun selectionCommandsMapToTheirOwnActions() {
        val expected = mapOf(
            BrailleInputEvent.CMD_SELECTION_SELECT_ALL to ScreenReaderAction.SELECT_ALL,
            BrailleInputEvent.CMD_SELECTION_SELECT_CURRENT_TO_START to
                ScreenReaderAction.SELECT_CURRENT_TO_START,
            BrailleInputEvent.CMD_SELECTION_SELECT_CURRENT_TO_END to
                ScreenReaderAction.SELECT_CURRENT_TO_END,
            BrailleInputEvent.CMD_SELECT_PREVIOUS_CHARACTER to
                ScreenReaderAction.SELECT_PREVIOUS_CHARACTER,
            BrailleInputEvent.CMD_SELECT_NEXT_CHARACTER to
                ScreenReaderAction.SELECT_NEXT_CHARACTER,
            BrailleInputEvent.CMD_SELECT_PREVIOUS_WORD to
                ScreenReaderAction.SELECT_PREVIOUS_WORD,
            BrailleInputEvent.CMD_SELECT_NEXT_WORD to ScreenReaderAction.SELECT_NEXT_WORD,
        )
        assertEquals(7, expected.size)
        expected.forEach { (command, action) ->
            assertEquals("命令 $command", action, DisplayEditCommandPolicy.actionFor(command)?.action)
        }
    }

    @Test
    fun clipboardCommandsAreNotCrossed() {
        // 复制、剪切、粘贴三者张冠李戴是最危险的一类错：剪切按成粘贴会毁内容。
        assertEquals(ScreenReaderAction.COPY, action(BrailleInputEvent.CMD_SELECTION_COPY))
        assertEquals(ScreenReaderAction.CUT, action(BrailleInputEvent.CMD_SELECTION_CUT))
        assertEquals(ScreenReaderAction.PASTE, action(BrailleInputEvent.CMD_SELECTION_PASTE))
    }

    @Test
    fun cursorMovesAreSilentAndGoByTheRightGranularity() {
        assertEquals(
            ScreenReaderAction.FOCUS_PREVIOUS_CHARACTER,
            action(BrailleInputEvent.CMD_NAV_CHARACTER_PREVIOUS))
        assertEquals(
            ScreenReaderAction.FOCUS_NEXT_CHARACTER,
            action(BrailleInputEvent.CMD_NAV_CHARACTER_NEXT))
        assertEquals(
            ScreenReaderAction.FOCUS_PREVIOUS_WORD,
            action(BrailleInputEvent.CMD_NAV_WORD_PREVIOUS))
        assertEquals(
            ScreenReaderAction.FOCUS_NEXT_WORD,
            action(BrailleInputEvent.CMD_NAV_WORD_NEXT))
        // 光标移动后读屏会自己念光标处的内容，再播「已移动」反而抢话。
        for (command in listOf(
            BrailleInputEvent.CMD_NAV_CHARACTER_PREVIOUS,
            BrailleInputEvent.CMD_NAV_CHARACTER_NEXT,
            BrailleInputEvent.CMD_NAV_WORD_PREVIOUS,
            BrailleInputEvent.CMD_NAV_WORD_NEXT,
        )) {
            assertEquals("命令 $command 应静默成功", 0,
                DisplayEditCommandPolicy.actionFor(command)?.doneMessageRes)
        }
    }

    @Test
    fun selectionAndClipboardEachSpeakTheirOwnResult() {
        // 十条会出声的命令，文案必须两两不同：全是「已完成」等于没说。
        val loud = DisplayEditCommandPolicy.ACTIONS.values.filter { it.doneMessageRes != 0 }
        assertEquals(10, loud.size)
        assertEquals(10, loud.map { it.doneMessageRes }.toSet().size)
    }

    @Test
    fun policyNeverCapturesCommandsOwnedByOtherSubsystems() {
        // 输入点位、路由、激活、删除、逐项/逐行导航、全局键：各有各的主人，
        // 一旦被这张表抢走，对应功能会当场失效。
        val foreign = listOf(
            BrailleInputEvent.CMD_BRAILLE_KEY,
            BrailleInputEvent.CMD_ROUTE,
            BrailleInputEvent.CMD_ACTIVATE_CURRENT,
            BrailleInputEvent.CMD_KEY_DEL,
            BrailleInputEvent.CMD_KEY_FORWARD_DEL,
            BrailleInputEvent.CMD_KEY_ENTER,
            BrailleInputEvent.CMD_NAV_ITEM_PREVIOUS,
            BrailleInputEvent.CMD_NAV_ITEM_NEXT,
            BrailleInputEvent.CMD_NAV_LINE_PREVIOUS,
            BrailleInputEvent.CMD_NAV_LINE_NEXT,
            BrailleInputEvent.CMD_NAV_TOP,
            BrailleInputEvent.CMD_NAV_BOTTOM,
            BrailleInputEvent.CMD_NAV_PAN_LEFT,
            BrailleInputEvent.CMD_NAV_PAN_RIGHT,
            BrailleInputEvent.CMD_GLOBAL_BACK,
            BrailleInputEvent.CMD_TOGGLE_BRAILLE_GRADE,
        )
        for (command in foreign) {
            assertFalse("命令 $command 不归编辑类映射表管", command in DisplayEditCommandPolicy)
        }
        assertEquals(14, DisplayEditCommandPolicy.ACTIONS.size)
    }

    // ---------------------------------------------------------------- 聚焦门槛

    @Test
    fun gateRequiresBothTextAndEditability() {
        assertTrue(DisplayEditNodeGate.accepts(hasText = true, isEditable = true))
        // 只读文本：能选中复制吗？不能——这张表里有剪切和粘贴，整表统一只进可编辑框。
        assertFalse(DisplayEditNodeGate.accepts(hasText = true, isEditable = false))
        assertFalse(DisplayEditNodeGate.accepts(hasText = false, isEditable = true))
        assertFalse(DisplayEditNodeGate.accepts(hasText = false, isEditable = false))
    }

    @Test
    fun focusedModeNeverFallsBackToSearchingTheWindow() {
        // 点显器编辑命令：聚焦节点不合格就是失败，不能去窗口里找一个出来。
        assertFalse(DisplayEditNodeGate.allowsWindowSearch(focusedEditableOnly = true))
        // 屏幕键盘手势的既有行为保持不变。
        assertTrue(DisplayEditNodeGate.allowsWindowSearch(focusedEditableOnly = false))
    }

    // ---------------------------------------------------------------- 接线（源码契约）

    private fun projectFile(path: String): File {
        val candidates = listOf(File(path), File("..", path), File("../..", path))
        return candidates.firstOrNull { it.isFile }
            ?: error("找不到 $path（cwd=${System.getProperty("user.dir")}）")
    }

    private fun text(path: String) = projectFile(path).readText()

    private val pkg = "brailleback/src/main/java/com/linxi/brailleback/"

    @Test
    fun editCommandsAreCaughtAfterNavigationModesButBeforeUnknownCommand() {
        val src = text(pkg + "BrailleBackServiceDispatcher.kt")
        val modes = src.indexOf("if (switcher.onMappedInputEvent(event, content))")
        val edit = src.indexOf("if (handleDisplayEditCommand(event))")
        val unknown = src.lastIndexOf("FeedbackManager.TYPE_UNKNOWN_COMMAND")
        assertTrue("导航模式必须先接（它们有优先权）", modes in 0 until edit)
        assertTrue("编辑命令必须在「未知命令」之前被接住", edit in 0 until unknown)
    }

    @Test
    fun focusedFlagIsSetBeforeAndRestoredAfterTheAction() {
        val src = text(pkg + "ime/BrailleImeHostBridge.kt")
        val start = src.indexOf("fun performFocusedEditAction(")
        assertTrue(start >= 0)
        val body = src.substring(start, src.indexOf("override fun performAction", start))
        val set = body.indexOf("nodeActions.focusedEditableOnly = true")
        val act = body.indexOf("return performAction(action)")
        val restore = body.indexOf("nodeActions.focusedEditableOnly = restore")
        assertTrue("必须先置位再执行", set in 0 until act)
        // 不在 finally 里还原，一旦动作抛异常标志就永远是 true，
        // 屏幕键盘的手势会悄悄失去搜索回退。
        assertTrue("必须用 try/finally 还原",
            Regex("""try\s*\{[^}]*return performAction\(action\)[^}]*\}\s*finally\s*\{[^}]*focusedEditableOnly = restore""")
                .containsMatchIn(body))
        assertTrue(restore > act)
    }

    @Test
    fun focusedModeGivesUpBeforeTouchingTheWindow() {
        val src = text(pkg + "ime/BrailleImeHostNodeActions.kt")
        val start = src.indexOf("fun findTextNode()")
        val search = src.indexOf("service.getRootInActiveWindow()", start)
        val guard = src.indexOf(
            "if (!DisplayEditNodeGate.allowsWindowSearch(focusedOnly))", start)
        assertTrue(start >= 0 && search > start)
        assertTrue("窗口搜索前必须先问过门槛", guard in start until search)
        val giveUp = src.indexOf("return null", guard)
        assertTrue("门槛不过就直接返回", giveUp in guard until search)
    }

    @Test
    fun focusedModeFeedsRealEditabilityIntoTheGate() {
        // 门槛本身是纯函数，调用点必须真的把「节点是否可编辑」喂进去，
        // 否则只读文本也会被当成编辑框（只读文本上「粘贴」必失败，「剪切」更糟）。
        val src = text(pkg + "ime/BrailleImeHostNodeActions.kt")
        val call = Regex(
            """DisplayEditNodeGate\.accepts\(\s*hasText = node\?\.getText\(\) != null,\s*isEditable = node\?\.isEditable == true,\s*\)""")
        assertTrue(
            "调用点必须把「有文本」与「可编辑」原样喂给门槛",
            call.containsMatchIn(src))
    }

    @Test
    fun compositionIsSettledBeforeTheActionAndDotsBeforeComposing() {
        val handler = text(pkg + "DisplayEditCommandHandler.kt")
        val settle = handler.indexOf("settleCompositionForExternalAction()")
        val act = handler.indexOf("bridge.performFocusedEditAction(spec.action)")
        assertTrue("先落定组合态，再做动作", settle in 0 until act)

        val engine = text(pkg + "BrailleImeInputEngine.kt")
        val fn = engine.indexOf("fun BrailleIME.settleCompositionForExternalAction()")
        assertTrue(fn >= 0)
        // 函数体到下一个文档注释开头为止（函数内有 if 块，不能按第一个右花括号截）。
        val body = engine.substring(fn, engine.indexOf("\n/**", fn))
        val flush = body.indexOf("flushPendingDots(engine)")
        val cancel = body.indexOf("cancelComposingText()")
        assertTrue("攒点要先作为一格交出去", flush in 0 until cancel)
    }

    @Test
    fun everyMappedActionIsImplementedByTheHostBridge() {
        val bridge = text(pkg + "ime/BrailleImeHostBridge.kt")
        for (spec in DisplayEditCommandPolicy.ACTIONS.values) {
            val needle = "ScreenReaderAction.${spec.action.name} ->"
            assertTrue("桥接里没有实现 ${spec.action.name}", bridge.contains(needle))
        }
    }

    @Test
    fun everySpokenMessageExistsInBothLanguages() {
        val names = Regex("""R\.string\.(edit_[a-z_]+)""")
            .findAll(text(pkg + "DisplayEditCommandPolicy.kt") +
                text(pkg + "DisplayEditCommandHandler.kt"))
            .map { it.groupValues[1] }
            .toSet()
        assertEquals(11, names.size)
        for (lang in listOf("values", "values-zh-rCN")) {
            val xml = text("brailleback/src/main/res/$lang/strings.xml")
            for (name in names) {
                assertTrue("$lang 缺少 $name", xml.contains("name=\"$name\""))
            }
        }
        // 文案不能是空的或只有一个占位符。
        val zh = text("brailleback/src/main/res/values-zh-rCN/strings.xml")
        for (name in names) {
            val value = Regex("""name="$name">(.*?)<""").find(zh)?.groupValues?.get(1)
            assertNotEquals("zh 的 $name 没有取到", null, value)
            assertTrue("zh 的 $name 文案过短", value!!.length >= 2)
        }
    }

    private fun action(command: Int) = DisplayEditCommandPolicy.actionFor(command)?.action
}
