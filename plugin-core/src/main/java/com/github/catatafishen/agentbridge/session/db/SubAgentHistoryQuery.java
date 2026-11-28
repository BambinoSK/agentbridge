package com.github.catatafishen.agentbridge.session.db;

import org.jetbrains.annotations.NotNull;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * The sub-agent half of {@link ConversationQuery}: WHERE clauses that look inside a turn's sub-agents, and the
 * loader for {@link ConversationQuery.SubAgentSummary}.
 *
 * <p>Sub-agents are stored apart from the main agent's events ({@code sub_agent_events} for the launch and
 * {@code sub_agent_children} for what happened inside, schema v9), so statistics and the default history search
 * see only the main agent. A query reaches into them only when it asks to.
 *
 * <p>Every clause is correlated on the outer {@code turns t} row, the way the main filters are, and appends its
 * own bind parameters to {@code sqlParams} in placeholder order.
 */
final class SubAgentHistoryQuery {

    private static final String SUB_AGENT_EXISTS = """
        EXISTS (
          SELECT 1 FROM events e_sa
          JOIN sub_agent_events sa ON sa.event_id = e_sa.id
          WHERE e_sa.turn_id = t.id AND (%s)
        )""";

    private static final String CHILD_EXISTS = """
        EXISTS (
          SELECT 1 FROM events e_sc
          JOIN sub_agent_children sc ON sc.sub_agent_event_id = e_sc.id
          WHERE e_sc.turn_id = t.id AND sc.child_type = ? AND (%s)
        )""";

    private SubAgentHistoryQuery() {
    }

    /**
     * Agent-written text around a sub-agent: the prompt and description the main agent gave it, its result and
     * its replies. The sub-agent counterpart of the assistant text, and of the combined search's text events.
     */
    @NotNull
    static String assistantTextClause(@NotNull String likePattern, @NotNull List<Object> sqlParams) {
        return "(" + subAgent(
            "lower(sa.prompt_text) LIKE ? OR lower(sa.description) LIKE ? OR lower(sa.result_text) LIKE ?",
            likePattern, sqlParams, 3)
            + " OR " + child(ConversationWriter.SUB_AGENT_CHILD_TEXT, "lower(sc.content) LIKE ?", likePattern,
            sqlParams, 1) + ")";
    }

    /**
     * A tool the sub-agent called, or the sub-agent's own type, so that a search for {@code explore} finds the
     * turns that started one.
     */
    @NotNull
    static String toolNameClause(@NotNull String likePattern, @NotNull List<Object> sqlParams) {
        return "(" + subAgent("lower(sa.agent_type) LIKE ?", likePattern, sqlParams, 1)
            + " OR " + child(ConversationWriter.SUB_AGENT_CHILD_TOOL_CALL, "lower(sc.tool_name) LIKE ?",
            likePattern, sqlParams, 1) + ")";
    }

    /**
     * A file the sub-agent's tool calls name. Child rows keep no {@code file_path} column, so this matches the
     * tool arguments, which also hit a path mentioned in other text there.
     */
    @NotNull
    static String filePathClause(@NotNull String likePattern, @NotNull List<Object> sqlParams) {
        return child(ConversationWriter.SUB_AGENT_CHILD_TOOL_CALL, "lower(sc.arguments) LIKE ?", likePattern,
            sqlParams, 1);
    }

    /**
     * The sub-agent clauses for a free-text search, one per searched scope. The user's prompt has no sub-agent
     * counterpart; text events match the same text as {@link #assistantTextClause}.
     */
    @NotNull
    static List<String> combinedTextClauses(
        @NotNull Set<ConversationQuery.SearchScope> scopes,
        @NotNull String likePattern,
        @NotNull List<Object> sqlParams
    ) {
        List<String> clauses = new ArrayList<>();
        if (scopes.contains(ConversationQuery.SearchScope.TEXT_EVENTS)) {
            clauses.add(assistantTextClause(likePattern, sqlParams));
        }
        if (scopes.contains(ConversationQuery.SearchScope.THINKING)) {
            clauses.add(child(ConversationWriter.SUB_AGENT_CHILD_THINKING, "lower(sc.content) LIKE ?", likePattern,
                sqlParams, 1));
        }
        if (scopes.contains(ConversationQuery.SearchScope.TOOL_CALLS)) {
            clauses.add(child(ConversationWriter.SUB_AGENT_CHILD_TOOL_CALL,
                "lower(sc.arguments) LIKE ? OR lower(sc.result) LIKE ?", likePattern, sqlParams, 2));
        }
        return clauses;
    }

    private static String subAgent(
        String condition, String likePattern, List<Object> sqlParams, int placeholders) {
        addTimes(sqlParams, likePattern, placeholders);
        return SUB_AGENT_EXISTS.formatted(condition);
    }

    private static String child(
        String childType, String condition, String likePattern, List<Object> sqlParams, int placeholders) {
        sqlParams.add(childType);
        addTimes(sqlParams, likePattern, placeholders);
        return CHILD_EXISTS.formatted(condition);
    }

    private static void addTimes(List<Object> sqlParams, String value, int times) {
        for (int i = 0; i < times; i++) {
            sqlParams.add(value);
        }
    }

    /**
     * The sub-agents a turn started, in order, with their replies, and their reasoning and tool calls when asked.
     */
    @NotNull
    static List<ConversationQuery.SubAgentSummary> load(
        @NotNull Connection conn, @NotNull String turnId, boolean includeThinking, boolean includeToolCalls
    ) throws SQLException {
        List<ConversationQuery.SubAgentSummary> result = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement("""
            SELECT e.id, sa.agent_type, sa.description, sa.prompt_text, sa.result_text, sa.status
            FROM events e
            JOIN sub_agent_events sa ON sa.event_id = e.id
            WHERE e.turn_id = ?
            ORDER BY e.sequence_num
            """)) {
            ps.setString(1, turnId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Children children = loadChildren(conn, rs.getString(1), includeThinking, includeToolCalls);
                    result.add(new ConversationQuery.SubAgentSummary(
                        rs.getString(2),
                        nullToEmpty(rs.getString(3)),
                        rs.getString(4),
                        rs.getString(5),
                        rs.getString(6),
                        children.texts(), children.thinkingBlocks(), children.toolCalls()
                    ));
                }
            }
        }
        return result;
    }

    private record Children(
        List<String> texts, List<String> thinkingBlocks, List<ConversationQuery.ToolCallSummary> toolCalls) {
    }

    private static Children loadChildren(
        Connection conn, String subAgentEventId, boolean includeThinking, boolean includeToolCalls
    ) throws SQLException {
        Children children = new Children(new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
        try (PreparedStatement ps = conn.prepareStatement("""
            SELECT child_type, content, tool_name, arguments, status, length(CAST(result AS BLOB))
            FROM sub_agent_children
            WHERE sub_agent_event_id = ?
            ORDER BY sequence_num
            """)) {
            ps.setString(1, subAgentEventId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    addChild(children, rs, includeThinking, includeToolCalls);
                }
            }
        }
        return children;
    }

    private static void addChild(
        Children children, ResultSet rs, boolean includeThinking, boolean includeToolCalls) throws SQLException {
        String type = rs.getString(1);
        if (ConversationWriter.SUB_AGENT_CHILD_TEXT.equals(type)) {
            children.texts().add(nullToEmpty(rs.getString(2)));
        } else if (ConversationWriter.SUB_AGENT_CHILD_THINKING.equals(type) && includeThinking) {
            children.thinkingBlocks().add(nullToEmpty(rs.getString(2)));
        } else if (ConversationWriter.SUB_AGENT_CHILD_TOOL_CALL.equals(type) && includeToolCalls) {
            int outputSize = rs.getInt(6);
            Integer outputSizeOrNull = rs.wasNull() ? null : outputSize;
            children.toolCalls().add(new ConversationQuery.ToolCallSummary(
                nullToEmpty(rs.getString(3)), rs.getString(4), rs.getString(5), outputSizeOrNull));
        }
    }

    @NotNull
    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }
}
