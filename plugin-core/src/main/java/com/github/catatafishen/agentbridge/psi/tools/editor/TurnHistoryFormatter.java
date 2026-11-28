package com.github.catatafishen.agentbridge.psi.tools.editor;

import com.github.catatafishen.agentbridge.session.db.ConversationQuery;
import org.jetbrains.annotations.NotNull;

import java.util.List;

/**
 * Text lines for the parts of a {@code query_conversation_history} turn that repeat at two depths: tool calls
 * (the main agent's and a sub-agent's) and the sub-agent blocks that hold them.
 */
final class TurnHistoryFormatter {

    private static final int MAX_ARGUMENT_CHARS = 120;
    /**
     * Cap for each sub-agent prompt, result, reply and reasoning block.
     */
    static final int MAX_SUB_AGENT_FIELD_CHARS = 1500;
    private static final String SUB_AGENT_INDENT = "    ";

    private TurnHistoryFormatter() {
    }

    /**
     * One line per tool call: {@code <indent>→ name args → N bytes [status]}, with the arguments on one line and
     * cut to {@value #MAX_ARGUMENT_CHARS} characters.
     */
    static void appendToolCall(
        @NotNull StringBuilder sb, @NotNull String indent, @NotNull ConversationQuery.ToolCallSummary tc) {
        sb.append(indent).append("→ ").append(tc.toolName());
        if (tc.arguments() != null && !tc.arguments().isEmpty()) {
            String args = tc.arguments().replace("\n", " ");
            if (args.length() > MAX_ARGUMENT_CHARS) args = args.substring(0, MAX_ARGUMENT_CHARS - 3) + "...";
            sb.append(" ").append(args);
        }
        if (tc.outputSizeBytes() != null) {
            sb.append(" → ").append(tc.outputSizeBytes()).append(" bytes");
        }
        if (tc.status() != null && !tc.status().isEmpty()) {
            sb.append(" [").append(tc.status()).append("]");
        }
        sb.append("\n");
    }

    /**
     * A block per sub-agent: a header with its type, description and status, then the prompt it was given, its
     * result, its replies, and (when they were loaded) its reasoning and tool calls, indented under the header.
     * Each text field is cut to {@value #MAX_SUB_AGENT_FIELD_CHARS} characters.
     */
    static void appendSubAgents(
        @NotNull StringBuilder sb, @NotNull List<ConversationQuery.SubAgentSummary> subAgents) {
        for (ConversationQuery.SubAgentSummary sa : subAgents) {
            sb.append("  [sub-agent:").append(sa.agentType()).append("]");
            if (!sa.description().isEmpty()) sb.append(" ").append(sa.description());
            if (sa.status() != null && !sa.status().isEmpty()) sb.append(" (").append(sa.status()).append(")");
            sb.append("\n");
            appendField(sb, "prompt", sa.prompt());
            appendField(sb, "result", sa.result());
            for (String text : sa.texts()) {
                appendField(sb, "reply", text);
            }
            for (String block : sa.thinkingBlocks()) {
                appendField(sb, "thinking", block);
            }
            for (ConversationQuery.ToolCallSummary tc : sa.toolCalls()) {
                appendToolCall(sb, SUB_AGENT_INDENT, tc);
            }
        }
    }

    private static void appendField(@NotNull StringBuilder sb, @NotNull String label, String value) {
        if (value == null || value.isBlank()) return;
        String[] lines = cut(value.strip()).split("\n", -1);
        sb.append(SUB_AGENT_INDENT).append(label).append(": ").append(lines[0].stripTrailing()).append("\n");
        for (int i = 1; i < lines.length; i++) {
            String line = lines[i].stripTrailing();
            if (!line.isEmpty()) sb.append(SUB_AGENT_INDENT).append("  ").append(line);
            sb.append("\n");
        }
    }

    /**
     * Keeps one long sub-agent report from using up the response budget, which would hide the later turns.
     */
    @NotNull
    static String cut(@NotNull String value) {
        if (value.length() <= MAX_SUB_AGENT_FIELD_CHARS) return value;
        return value.substring(0, MAX_SUB_AGENT_FIELD_CHARS)
            + " ... [" + (value.length() - MAX_SUB_AGENT_FIELD_CHARS) + " more characters]";
    }
}
