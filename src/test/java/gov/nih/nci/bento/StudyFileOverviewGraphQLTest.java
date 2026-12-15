package gov.nih.nci.bento;

import gov.nih.nci.bento.controller.GraphQLController;
import gov.nih.nci.bento.graphql.BentoGraphQL;
import gov.nih.nci.bento.model.ConfigurationDAO;
import graphql.ExecutionInput;
import graphql.ExecutionResult;
import graphql.GraphQL;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.yaml.snakeyaml.Yaml;

import java.io.InputStream;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * Tests for GraphQL queries added in CTDC-2034:
 * StudyFileOverviewByStudyShortName, numberOfStudyFiles, and related count queries.
 */
@ExtendWith(MockitoExtension.class)
public class StudyFileOverviewGraphQLTest {

    @Mock
    private ConfigurationDAO config;

    @Mock
    private BentoGraphQL bentoGraphQL;

    @Mock
    private GraphQL graphQL;

    @Mock
    private ExecutionResult executionResult;

    private GraphQLController controller;

    @BeforeEach
    public void setUp() {
        controller = new GraphQLController(config, bentoGraphQL);
    }

    @Test
    public void studyAndParticipantCountsDoNotUseFileIndex() throws Exception {
        try (InputStream input = ClassLoader.getSystemResourceAsStream("yaml/facet_search_es.yml")) {
            assertNotNull(input);
            Map<?, ?> yaml = new Yaml().load(input);
            List<?> queries = (List<?>) yaml.get("queries");
            Map<?, ?> search = queries.stream().map(Map.class::cast)
                    .filter(query -> "searchParticipants".equals(query.get("name")))
                    .findFirst().orElseThrow();
            List<?> fields = (List<?>) search.get("returnFields");
            Map<?, ?> studies = fields.stream().map(Map.class::cast)
                    .filter(field -> "numberOfStudies".equals(field.get("name")))
                    .findFirst().orElseThrow();
            assertEquals(List.of("widgets_facets_counts"), studies.get("index"));
            Map<?, ?> filter = (Map<?, ?>) studies.get("filter");
            assertEquals("aggregation", filter.get("type"));
            assertEquals("study_short_name", filter.get("selectedField"));
            assertNotEquals(true, filter.get("ignoreSelectedField"));
            assertEquals("count_bucket_keys", ((Map<?, ?>) studies.get("result")).get("method"));

            for (String count : List.of("numberOfParticipants", "numberOfDiagnoses",
                    "numberOfTherapies", "numberOfSpecimens")) {
                Map<?, ?> field = fields.stream().map(Map.class::cast)
                        .filter(entry -> count.equals(entry.get("name"))).findFirst().orElseThrow();
                assertFalse(count + " must be counted from participant-level indices, not file documents",
                        ((List<?>) field.get("index")).contains("tab_data_files"));
            }
        }
    }

    @Test
    public void participantFacetsIncludeStudyLevelFilesOfEveryFormat() throws Exception {
        try (InputStream input = ClassLoader.getSystemResourceAsStream("yaml/es_indices_ctdc.yml")) {
            assertNotNull(input);
            Map<?, ?> yaml = new Yaml().load(input);
            String cypher = ((List<?>) yaml.get("Indices")).stream().map(Map.class::cast)
                    .filter(index -> "widgets_facets_counts".equals(index.get("index_name")))
                    .map(index -> ((String) index.get("cypher_query")).replaceAll("\\s+", " "))
                    .findFirst().orElseThrow();
            assertTrue(cypher.contains("OPTIONAL MATCH (study)<-[:associated_with]-(study_zip_file:file) "
                    + "WHERE NOT (study_zip_file)--(:participant) "
                    + "AND NOT (study_zip_file)-[:associated_with]->(:specimen)"));
            assertFalse("Study-level files must not be limited to ZIP format",
                    cypher.contains("study_zip_file.data_file_format, '')) = 'zip'"));
            assertTrue(cypher.contains("COLLECT(DISTINCT study_zip_file.data_file_type)"));
        }
    }

    // --- StudyFileOverviewByStudyShortName ---

    @Test
    public void studyFileOverviewByStudyShortName_validQuery_returnsOk() {
        String requestBody = "{\"query\": \"{ StudyFileOverviewByStudyShortName(study_short_name: \\\"TEST\\\") { study_id data_file_name } }\", \"variables\": {}}";
        HttpEntity<String> httpEntity = new HttpEntity<>(requestBody);

        when(bentoGraphQL.getPrivateGraphQL()).thenReturn(graphQL);
        when(config.isAllowGraphQLQuery()).thenReturn(true);
        when(graphQL.execute(any(ExecutionInput.class))).thenReturn(executionResult);
        when(executionResult.toSpecification()).thenReturn(Map.of(
                "data", Map.of("StudyFileOverviewByStudyShortName", List.of(
                        Map.of("study_id", "S001", "data_file_name", "file1.csv")
                ))
        ));

        ResponseEntity<String> response = controller.getPrivateGraphQLResponse(httpEntity);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertNotNull(response.getBody());
        verify(graphQL).execute(any(ExecutionInput.class));
    }

    @Test
    public void studyFileOverviewByStudyShortName_queriesDisabled_returnsForbidden() {
        String requestBody = "{\"query\": \"{ StudyFileOverviewByStudyShortName(study_short_name: \\\"TEST\\\") { study_id } }\", \"variables\": {}}";
        HttpEntity<String> httpEntity = new HttpEntity<>(requestBody);

        when(bentoGraphQL.getPrivateGraphQL()).thenReturn(graphQL);
        lenient().when(config.isAllowGraphQLQuery()).thenReturn(false);

        ResponseEntity<String> response = controller.getPrivateGraphQLResponse(httpEntity);

        assertEquals(HttpStatus.FORBIDDEN, response.getStatusCode());
        assertNotNull(response.getBody());
        assertTrue(response.getBody().contains("disabled"));
        verify(graphQL, never()).execute(any(ExecutionInput.class));
    }

    @Test
    public void studyFileOverviewByStudyShortName_returnsFileInfoNestedFields() {
        String requestBody = "{\"query\": \"{ StudyFileOverviewByStudyShortName(study_short_name: \\\"TEST\\\") { file_info { data_file_uuid data_file_format } } }\", \"variables\": {}}";
        HttpEntity<String> httpEntity = new HttpEntity<>(requestBody);

        when(bentoGraphQL.getPrivateGraphQL()).thenReturn(graphQL);
        when(config.isAllowGraphQLQuery()).thenReturn(true);
        when(graphQL.execute(any(ExecutionInput.class))).thenReturn(executionResult);
        when(executionResult.toSpecification()).thenReturn(Map.of(
                "data", Map.of("StudyFileOverviewByStudyShortName", List.of(
                        Map.of("file_info", List.of(
                                Map.of("data_file_uuid", "uuid-001", "data_file_format", "CSV")
                        ))
                ))
        ));

        ResponseEntity<String> response = controller.getPrivateGraphQLResponse(httpEntity);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertNotNull(response.getBody());
        verify(graphQL).execute(any(ExecutionInput.class));
    }

    @Test
    public void studyFileOverviewByStudyShortName_returnsBiospecimenInfoNestedFields() {
        String requestBody = "{\"query\": \"{ StudyFileOverviewByStudyShortName(study_short_name: \\\"TEST\\\") { biospecimen_info { specimen_record_id } } }\", \"variables\": {}}";
        HttpEntity<String> httpEntity = new HttpEntity<>(requestBody);

        when(bentoGraphQL.getPrivateGraphQL()).thenReturn(graphQL);
        when(config.isAllowGraphQLQuery()).thenReturn(true);
        when(graphQL.execute(any(ExecutionInput.class))).thenReturn(executionResult);
        when(executionResult.toSpecification()).thenReturn(Map.of(
                "data", Map.of("StudyFileOverviewByStudyShortName", List.of(
                        Map.of("biospecimen_info", List.of(
                                Map.of("specimen_record_id", "spec-001")
                        ))
                ))
        ));

        ResponseEntity<String> response = controller.getPrivateGraphQLResponse(httpEntity);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertNotNull(response.getBody());
        verify(graphQL).execute(any(ExecutionInput.class));
    }

    // --- numberOfStudyFiles ---

    @Test
    public void numberOfStudyFiles_validQuery_returnsCount() {
        String requestBody = "{\"query\": \"{ numberOfStudyFiles }\", \"variables\": {}}";
        HttpEntity<String> httpEntity = new HttpEntity<>(requestBody);

        when(bentoGraphQL.getPrivateGraphQL()).thenReturn(graphQL);
        when(config.isAllowGraphQLQuery()).thenReturn(true);
        when(graphQL.execute(any(ExecutionInput.class))).thenReturn(executionResult);
        when(executionResult.toSpecification()).thenReturn(Map.of(
                "data", Map.of("numberOfStudyFiles", 42)
        ));

        ResponseEntity<String> response = controller.getPrivateGraphQLResponse(httpEntity);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertNotNull(response.getBody());
        verify(graphQL).execute(any(ExecutionInput.class));
    }

    // --- studyFileOverviewCountByDataFileType / Format ---

    @Test
    public void studyFileOverviewCountByDataFileType_validQuery_returnsGroupCounts() {
        String requestBody = "{\"query\": \"{ studyFileOverviewCountByDataFileType { group count } }\", \"variables\": {}}";
        HttpEntity<String> httpEntity = new HttpEntity<>(requestBody);

        when(bentoGraphQL.getPrivateGraphQL()).thenReturn(graphQL);
        when(config.isAllowGraphQLQuery()).thenReturn(true);
        when(graphQL.execute(any(ExecutionInput.class))).thenReturn(executionResult);
        when(executionResult.toSpecification()).thenReturn(Map.of(
                "data", Map.of("studyFileOverviewCountByDataFileType", List.of(
                        Map.of("group", "Clinical", "count", 10),
                        Map.of("group", "Genomic", "count", 5)
                ))
        ));

        ResponseEntity<String> response = controller.getPrivateGraphQLResponse(httpEntity);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertNotNull(response.getBody());
        verify(graphQL).execute(any(ExecutionInput.class));
    }

    @Test
    public void studyFileOverviewCountByDataFileFormat_validQuery_returnsGroupCounts() {
        String requestBody = "{\"query\": \"{ studyFileOverviewCountByDataFileFormat { group count } }\", \"variables\": {}}";
        HttpEntity<String> httpEntity = new HttpEntity<>(requestBody);

        when(bentoGraphQL.getPrivateGraphQL()).thenReturn(graphQL);
        when(config.isAllowGraphQLQuery()).thenReturn(true);
        when(graphQL.execute(any(ExecutionInput.class))).thenReturn(executionResult);
        when(executionResult.toSpecification()).thenReturn(Map.of(
                "data", Map.of("studyFileOverviewCountByDataFileFormat", List.of(
                        Map.of("group", "CSV", "count", 8),
                        Map.of("group", "TSV", "count", 3)
                ))
        ));

        ResponseEntity<String> response = controller.getPrivateGraphQLResponse(httpEntity);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertNotNull(response.getBody());
        verify(graphQL).execute(any(ExecutionInput.class));
    }

    // --- filterStudyFileOverviewCountByDataFileType / Format ---

    @Test
    public void filterStudyFileOverviewCountByDataFileType_validQuery_returnsFilteredGroupCounts() {
        String requestBody = "{\"query\": \"{ filterStudyFileOverviewCountByDataFileType { group count } }\", \"variables\": {}}";
        HttpEntity<String> httpEntity = new HttpEntity<>(requestBody);

        when(bentoGraphQL.getPrivateGraphQL()).thenReturn(graphQL);
        when(config.isAllowGraphQLQuery()).thenReturn(true);
        when(graphQL.execute(any(ExecutionInput.class))).thenReturn(executionResult);
        when(executionResult.toSpecification()).thenReturn(Map.of(
                "data", Map.of("filterStudyFileOverviewCountByDataFileType", List.of(
                        Map.of("group", "Clinical", "count", 4)
                ))
        ));

        ResponseEntity<String> response = controller.getPrivateGraphQLResponse(httpEntity);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertNotNull(response.getBody());
        verify(graphQL).execute(any(ExecutionInput.class));
    }

    @Test
    public void filterStudyFileOverviewCountByDataFileFormat_validQuery_returnsFilteredGroupCounts() {
        String requestBody = "{\"query\": \"{ filterStudyFileOverviewCountByDataFileFormat { group count } }\", \"variables\": {}}";
        HttpEntity<String> httpEntity = new HttpEntity<>(requestBody);

        when(bentoGraphQL.getPrivateGraphQL()).thenReturn(graphQL);
        when(config.isAllowGraphQLQuery()).thenReturn(true);
        when(graphQL.execute(any(ExecutionInput.class))).thenReturn(executionResult);
        when(executionResult.toSpecification()).thenReturn(Map.of(
                "data", Map.of("filterStudyFileOverviewCountByDataFileFormat", List.of(
                        Map.of("group", "CSV", "count", 2)
                ))
        ));

        ResponseEntity<String> response = controller.getPrivateGraphQLResponse(httpEntity);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertNotNull(response.getBody());
        verify(graphQL).execute(any(ExecutionInput.class));
    }

    // --- Parameter limit guard ---

    @Test
    public void studyFileOverviewByStudyShortName_parameterListExceedsLimit_returnsBadRequest() {
        java.util.List<String> largeList = new java.util.ArrayList<>();
        for (int i = 0; i < 1001; i++) {
            largeList.add("item" + i);
        }
        String largeListJson = largeList.toString().replace("[", "[\"").replace(", ", "\", \"").replace("]", "\"]");
        String requestBody = "{\"query\": \"{ StudyFileOverviewByStudyShortName(study_short_name: \\\"TEST\\\") { study_id } }\", \"variables\": {\"ids\": " + largeListJson + "}}";
        HttpEntity<String> httpEntity = new HttpEntity<>(requestBody);

        when(bentoGraphQL.getPrivateGraphQL()).thenReturn(graphQL);

        ResponseEntity<String> response = controller.getPrivateGraphQLResponse(httpEntity);

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        verify(graphQL, never()).execute(any(ExecutionInput.class));
    }
}
