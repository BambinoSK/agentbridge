package com.github.catatafishen.agentbridge.psi.tools.editor;

import com.github.catatafishen.agentbridge.session.db.ConversationQuery;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TurnHistoryFormatterTest {

    private static String toolCall(String indent, ConversationQuery.ToolCallSummary tc) {
        StringBuilder sb = new StringBuilder();
        TurnHistoryFormatter.appendToolCall(sb, indent, tc);
        return sb.toString();
    }

    private static String subAgents(ConversationQuery.SubAgentSummary... subAgents) {
        StringBuilder sb = new StringBuilder();
        TurnHistoryFormatter.appendSubAgents(sb, List.of(subAgents));
        return sb.toString();
    }

    @Test
    void toolCallLineHasNameArgumentsSizeAndStatus() {
        assertEquals("  → read_file {\"path\": \"a\"} → 12 bytes [completed]\n",
            toolCall("  ", new ConversationQuery.ToolCallSummary("read_file", "{\"path\":\n\"a\"}", "completed", 12)));
    }

    @Test
    void toolCallArgumentsAreCutAt120Characters() {
        String line = toolCall("", new ConversationQuery.ToolCallSummary("t", "x".repeat(200), null, null));
        assertEquals("→ t " + "x".repeat(117) + "...\n", line);
    }

    @Test
    void toolCallWithoutArgumentsSizeOrStatusIsJustTheName() {
        assertEquals("    → sleep\n", toolCall("    ", new ConversationQuery.ToolCallSummary("sleep", "", "", null)));
    }

    @Test
    void subAgentBlockListsLaunchRepliesReasoningAndToolsIndented() {
        String out = subAgents(new ConversationQuery.SubAgentSummary(
            "explore", "Find config", "Look for it\nin src", "Done", "completed",
            List.of("Found it"), List.of("Check src first"),
            List.of(new ConversationQuery.ToolCallSummary("read_file", "{}", "completed", 3))));
        assertEquals("""
              [sub-agent:explore] Find config (completed)
                prompt: Look for it
                  in src
                result: Done
                reply: Found it
                thinking: Check src first
                → read_file {} → 3 bytes [completed]
            """, out);
    }

    @Test
    void blankLinesInsideAFieldCarryNoIndent() {
        String out = subAgents(new ConversationQuery.SubAgentSummary(
            "general", "", null, null, null, List.of("Folders:\r\n\n- src\n"), List.of(), List.of()));
        assertEquals("  [sub-agent:general]\n    reply: Folders:\n\n      - src\n", out);
    }

    @Test
    void subAgentBlockLeavesOutEmptyFields() {
        String out = subAgents(new ConversationQuery.SubAgentSummary(
            "general", "", null, "  ", null, List.of(), List.of(), List.of()));
        assertEquals("  [sub-agent:general]\n", out);
    }

    @Test
    void aLongSubAgentFieldIsCutAndSaysHowMuchWasLeftOut() {
        int max = TurnHistoryFormatter.MAX_SUB_AGENT_FIELD_CHARS;
        String out = subAgents(new ConversationQuery.SubAgentSummary(
            "general", "", null, "r".repeat(max + 25), null, List.of(), List.of(), List.of()));
        assertEquals("  [sub-agent:general]\n    result: " + "r".repeat(max) + " ... [25 more characters]\n", out);
    }

    @Test
    void aFieldAtTheCapIsKeptWhole() {
        String exact = "x".repeat(TurnHistoryFormatter.MAX_SUB_AGENT_FIELD_CHARS);
        assertEquals(exact, TurnHistoryFormatter.cut(exact));
    }

    @Test
    void noSubAgentsAddNothing() {
        assertEquals("", subAgents());
    }
}
