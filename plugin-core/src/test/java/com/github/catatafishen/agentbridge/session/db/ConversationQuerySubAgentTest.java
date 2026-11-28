package com.github.catatafishen.agentbridge.session.db;

import com.github.catatafishen.agentbridge.bridge.EntryData;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Searching and loading sub-agents through {@link ConversationQuery}: the content filters reach into
 * {@code sub_agent_events} / {@code sub_agent_children} only when the query searches sub-agents, and the
 * summaries are loaded only when it shows them.
 */
class ConversationQuerySubAgentTest {

    private Connection conn;
    private ConversationWriter writer;
    private ConversationQuery query;

    @BeforeEach
    void setUp() throws ClassNotFoundException, SQLException {
        Class.forName("org.sqlite.JDBC");
        conn = DriverManager.getConnection("jdbc:sqlite::memory:");
        try (Statement s = conn.createStatement()) {
            s.execute("PRAGMA foreign_keys = ON");
        }
        ConversationDatabase database = new ConversationDatabase();
        database.initializeWithConnection(conn);
        writer = new ConversationWriter(database);
        query = new ConversationQuery(database);

        // t1: the main agent only. t2: the main agent starts a sub-agent that does the work.
        writer.recordEntries("sess-1", "OpenCode", "opencode", List.of(
            new EntryData.Prompt("Plain question", "2026-01-01T09:00:00Z", null, "t1", "t1"),
            new EntryData.Text("Main answer", "2026-01-01T09:00:01Z", "assistant", "m", "t1-text")));
        writer.recordEntries("sess-1", "OpenCode", "opencode", List.of(
            new EntryData.Prompt("Delegate it", "2026-01-01T10:00:00Z", null, "t2", "t2"),
            subAgent(),
            new EntryData.Text("Done, see the sub-agent", "2026-01-01T10:00:09Z", "assistant", "m", "t2-text")));
    }

    @AfterEach
    void tearDown() throws SQLException {
        if (conn != null) conn.close();
    }

    private static EntryData.SubAgent subAgent() {
        EntryData.SubAgent sa = new EntryData.SubAgent(
            "explore", "Find the cache config", "Look for the cache settings in the project",
            "Finished. The report follows.", "completed", 0, "call-1", false, null,
            "2026-01-01T10:00:01Z", "assistant", "m", "sa1");
        sa.setChildren(List.of(
            new EntryData.Thinking("Probably in a properties file", "2026-01-01T10:00:02Z", "explore", "m", "c1"),
            new EntryData.ToolCall("read_file", "{\"path\":\"src/CacheConfig.java\"}", "read", "class CacheConfig",
                "completed", null, null, false, null, null, "2026-01-01T10:00:03Z", "explore", "m", "c2"),
            new EntryData.Text("The TTL is 300 seconds", "2026-01-01T10:00:04Z", "explore", "m", "c3")));
        return sa;
    }

    private static ConversationQuery.QueryParams params(
        String assistantText, String toolName, String filePath, boolean searchSubAgents) {
        return new ConversationQuery.QueryParams(
            null, null, 10, null, null, assistantText, toolName, filePath, null, null,
            null, null, false, false, 8000, null, null, searchSubAgents, false);
    }

    private static ConversationQuery.QueryParams combined(String text, Set<ConversationQuery.SearchScope> scopes) {
        return new ConversationQuery.QueryParams(
            null, null, 10, null, null, null, null, null, null, null,
            null, null, false, false, 8000, text, scopes, true, false);
    }

    private List<String> turnIds(ConversationQuery.QueryParams params) {
        return query.query(params).stream().map(ConversationQuery.TurnSummary::turnId).toList();
    }

    @Nested
    class Filters {

        @Test
        void subAgentReplyIsNotFoundUnlessSubAgentsAreSearched() {
            assertTrue(turnIds(params("TTL is 300", null, null, false)).isEmpty());
            assertEquals(List.of("t2"), turnIds(params("TTL is 300", null, null, true)));
        }

        @Test
        void assistantTextMatchesTheSubAgentResult() {
            assertEquals(List.of("t2"), turnIds(params("report follows", null, null, true)));
        }

        @Test
        void assistantTextMatchesThePromptAndDescriptionTheSubAgentWasGiven() {
            assertEquals(List.of("t2"), turnIds(params("cache settings", null, null, true)));
            assertEquals(List.of("t2"), turnIds(params("find the cache", null, null, true)));
            assertTrue(turnIds(params("nothing like this", null, null, true)).isEmpty());
        }

        @Test
        void mainAgentTextStillMatchesWhenSubAgentsAreSearched() {
            assertEquals(List.of("t1"), turnIds(params("main answer", null, null, true)));
        }

        @Test
        void toolNameMatchesASubAgentToolCallAndTheSubAgentType() {
            assertTrue(turnIds(params(null, "read_file", null, false)).isEmpty());
            assertEquals(List.of("t2"), turnIds(params(null, "read_file", null, true)));
            assertEquals(List.of("t2"), turnIds(params(null, "explore", null, true)));
        }

        @Test
        void filePathMatchesTheSubAgentToolArguments() {
            assertTrue(turnIds(params(null, null, "CacheConfig", false)).isEmpty());
            assertEquals(List.of("t2"), turnIds(params(null, null, "cacheconfig", true)));
        }

        @Test
        void filtersCombineWithTheirBindParametersInOrder() {
            assertEquals(List.of("t2"), turnIds(params("TTL", "read_file", "CacheConfig", true)));
            assertTrue(turnIds(params("TTL", "write_file", "CacheConfig", true)).isEmpty());
        }
    }

    @Nested
    class CombinedText {

        @Test
        void textScopeSearchesSubAgentPromptsAndReplies() {
            Set<ConversationQuery.SearchScope> text = EnumSet.of(ConversationQuery.SearchScope.TEXT_EVENTS);
            assertEquals(List.of("t2"), turnIds(combined("cache settings", text)));
            assertEquals(List.of("t2"), turnIds(combined("300 seconds", text)));
        }

        @Test
        void thinkingScopeSearchesSubAgentReasoning() {
            assertEquals(List.of("t2"),
                turnIds(combined("properties file", EnumSet.of(ConversationQuery.SearchScope.THINKING))));
        }

        @Test
        void toolScopeSearchesSubAgentToolArgumentsAndResults() {
            Set<ConversationQuery.SearchScope> tools = EnumSet.of(ConversationQuery.SearchScope.TOOL_CALLS);
            assertEquals(List.of("t2"), turnIds(combined("CacheConfig.java", tools)));
            assertEquals(List.of("t2"), turnIds(combined("class cacheconfig", tools)));
        }

        @Test
        void userPromptScopeAloneDoesNotSearchSubAgents() {
            assertTrue(turnIds(combined("300 seconds", EnumSet.of(ConversationQuery.SearchScope.USER_PROMPT)))
                .isEmpty());
        }
    }

    @Nested
    class Loading {

        @Test
        void noSubAgentsAreLoadedUnlessShown() {
            ConversationQuery.TurnSummary turn = query.query(ConversationQuery.QueryParams.byTurnId("t2")).getFirst();
            assertTrue(turn.subAgents().isEmpty());
        }

        @Test
        void searchingSubAgentsDoesNotLoadThem() {
            ConversationQuery.TurnSummary turn = query.query(params("TTL is 300", null, null, true)).getFirst();
            assertEquals("t2", turn.turnId());
            assertTrue(turn.subAgents().isEmpty());
        }

        @Test
        void shownSubAgentCarriesItsLaunchAndRepliesButNotReasoningOrToolsByDefault() {
            ConversationQuery.SubAgentSummary sa = onlySubAgent(false, false);
            assertEquals("explore", sa.agentType());
            assertEquals("Find the cache config", sa.description());
            assertEquals("Look for the cache settings in the project", sa.prompt());
            assertEquals("Finished. The report follows.", sa.result());
            assertEquals("completed", sa.status());
            assertEquals(List.of("The TTL is 300 seconds"), sa.texts());
            assertTrue(sa.thinkingBlocks().isEmpty());
            assertTrue(sa.toolCalls().isEmpty());
        }

        @Test
        void reasoningAndToolCallsAreLoadedWhenAsked() {
            ConversationQuery.SubAgentSummary sa = onlySubAgent(true, true);
            assertEquals(List.of("Probably in a properties file"), sa.thinkingBlocks());
            assertEquals(1, sa.toolCalls().size());
            ConversationQuery.ToolCallSummary tc = sa.toolCalls().getFirst();
            assertEquals("read_file", tc.toolName());
            assertEquals("{\"path\":\"src/CacheConfig.java\"}", tc.arguments());
            assertEquals("completed", tc.status());
            assertEquals("class CacheConfig".length(), tc.outputSizeBytes());
        }

        @Test
        void aTurnWithoutSubAgentsHasAnEmptyList() {
            assertTrue(subAgentsOf("t1", true, true).isEmpty());
        }

        @Test
        void aSubAgentWithoutRecordedStepsStillShowsItsPromptAndResult() {
            writer.recordEntries("sess-1", "OpenCode", "opencode", List.of(
                new EntryData.Prompt("Old style", "2026-01-01T11:00:00Z", null, "t3", "t3"),
                new EntryData.SubAgent("general", "Summarise", "Summarise the log", "All good", null, 0, null,
                    false, null, "2026-01-01T11:00:01Z", "assistant", "m", "sa3")));

            ConversationQuery.SubAgentSummary sa = subAgentsOf("t3", true, true).getFirst();
            assertEquals("Summarise the log", sa.prompt());
            assertEquals("All good", sa.result());
            assertNull(sa.status());
            assertTrue(sa.texts().isEmpty());
            assertTrue(sa.toolCalls().isEmpty());
        }

        private ConversationQuery.SubAgentSummary onlySubAgent(boolean includeThinking, boolean includeToolCalls) {
            List<ConversationQuery.SubAgentSummary> subAgents = subAgentsOf("t2", includeThinking, includeToolCalls);
            assertEquals(1, subAgents.size());
            return subAgents.getFirst();
        }

        private List<ConversationQuery.SubAgentSummary> subAgentsOf(
            String turnId, boolean includeThinking, boolean includeToolCalls) {
            return query.query(new ConversationQuery.QueryParams(
                turnId, null, null, null, null, null, null, null, null, null,
                null, null, includeThinking, includeToolCalls, 8000, null, null, false, true)).getFirst().subAgents();
        }
    }
}
