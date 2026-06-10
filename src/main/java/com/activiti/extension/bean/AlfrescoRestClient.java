package com.activiti.extension.bean;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.*;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestTemplate;

import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

@Component("alfrescoRestClient")
public class AlfrescoRestClient {

    private static final Logger log = LoggerFactory.getLogger(AlfrescoRestClient.class);

    private final RestTemplate rest = new RestTemplate();
    private final ObjectMapper mapper = new ObjectMapper();

    @Value("${alfresco.rest.baseUrl}")
    private String baseUrl;

    @Value("${alfresco.rest.serviceUser}")
    private String serviceUser;

    @Value("${alfresco.rest.servicePassword}")
    private String servicePassword;

    // -------------------------------------------------------------------------
    // Lecture de nœud
    // -------------------------------------------------------------------------

    /** GET /nodes/{id}?include=properties → JsonNode "entry" (parentId + properties) */
    public JsonNode getNodeEntry(String nodeId) {
        String url = nodes(nodeId) + "?include=properties";
        try {
            ResponseEntity<String> resp = rest.exchange(url, HttpMethod.GET, authHeaders(), String.class);
            return mapper.readTree(resp.getBody()).path("entry");
        } catch (HttpClientErrorException e) {
            log.error("ACS GET {} — node='{}'", e.getStatusCode().value(), nodeId);
            throw e;
        } catch (Exception e) {
            throw new RuntimeException("Erreur lecture ACS node=" + nodeId, e);
        }
    }

    /** GET /nodes/{id}/content → bytes bruts du document */
    public byte[] getNodeContent(String nodeId) {
        String url = nodes(nodeId) + "/content";
        try {
            ResponseEntity<byte[]> resp = rest.exchange(url, HttpMethod.GET, authHeaders(), byte[].class);
            return resp.getBody();
        } catch (HttpClientErrorException e) {
            log.error("ACS GET content {} — node='{}'", e.getStatusCode().value(), nodeId);
            throw e;
        }
    }

    // -------------------------------------------------------------------------
    // Mise à jour de propriétés
    // -------------------------------------------------------------------------

    public void updateProperty(String nodeId, String property, String value) {
        updateProperties(nodeId, Collections.singletonMap(property, value));
    }

    public void updateProperties(String nodeId, Map<String, Object> properties) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set(HttpHeaders.AUTHORIZATION, basicAuth());

        HttpEntity<Map<String, Object>> entity = new HttpEntity<>(
                Collections.singletonMap("properties", properties), headers);

        try {
            rest.exchange(nodes(nodeId), HttpMethod.PUT, entity, String.class);
            log.info("ACS PUT OK : node='{}' properties={}", nodeId, properties);
        } catch (HttpClientErrorException e) {
            log.error("ACS PUT {} — node='{}' : {}", e.getStatusCode().value(), nodeId, e.getResponseBodyAsString());
            throw e;
        }
    }

    // -------------------------------------------------------------------------
    // Versioning
    // -------------------------------------------------------------------------

    /**
     * Crée une version majeure du document en téléchargeant puis réuploadant son contenu.
     * PUT /nodes/{id}/content?majorVersion=true&comment=...
     */
    public void createMajorVersion(String nodeId, String comment) {
        byte[] content = getNodeContent(nodeId);
        String mimeType = getNodeEntry(nodeId).path("content").path("mimeType").asText("application/octet-stream");
        updateNodeContent(nodeId, content, mimeType, true, comment);
        log.info("ACS version majeure créée : node='{}'", nodeId);
    }

    /**
     * PUT /nodes/{id}/content?majorVersion=true&comment=...
     * Content-Type: <mimeType>
     *
     * UriComponentsBuilder + URI (pas String) pour que RestTemplate
     * n'interprète pas les accents comme template → encodage correct.
     */
    public void updateNodeContent(String nodeId, byte[] content, String mimeType,
                                  boolean majorVersion, String comment) {
        // Variables URI → encode automatiquement les accents et caractères spéciaux
        URI uri = UriComponentsBuilder.fromHttpUrl(nodes(nodeId) + "/content")
                .queryParam("majorVersion", "{mv}")
                .queryParam("comment", "{c}")
                .build(majorVersion, comment);

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.parseMediaType(mimeType));
        headers.set(HttpHeaders.AUTHORIZATION, basicAuth());

        try {
            rest.exchange(uri, HttpMethod.PUT, new HttpEntity<>(content, headers), String.class);
        } catch (HttpClientErrorException e) {
            log.error("ACS PUT content {} — node='{}'", e.getStatusCode().value(), nodeId);
            throw e;
        }
    }

    // -------------------------------------------------------------------------
    // Rendition PDF
    // -------------------------------------------------------------------------

    /**
     * POST /nodes/{id}/renditions  body: {"id":"pdf"}
     * Ignore 409 (rendition déjà en cours ou existante).
     */
    public void requestRendition(String nodeId, String renditionId) {
        String url = nodes(nodeId) + "/renditions";
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set(HttpHeaders.AUTHORIZATION, basicAuth());

        try {
            rest.exchange(url, HttpMethod.POST,
                    new HttpEntity<>("{\"id\":\"" + renditionId + "\"}", headers), String.class);
        } catch (HttpClientErrorException e) {
            if (e.getStatusCode().value() != 409) {
                log.error("ACS rendition {} {} — node='{}'", renditionId, e.getStatusCode().value(), nodeId);
                throw e;
            }
            // 409 = déjà demandée, on continue
        }
    }

    /** GET /nodes/{id}/renditions/{renditionId} → "status" (CREATED | NOT_CREATED) */
    public String getRenditionStatus(String nodeId, String renditionId) {
        String url = nodes(nodeId) + "/renditions/" + renditionId;
        try {
            ResponseEntity<String> resp = rest.exchange(url, HttpMethod.GET, authHeaders(), String.class);
            return mapper.readTree(resp.getBody()).path("entry").path("status").asText("NOT_CREATED");
        } catch (HttpClientErrorException e) {
            if (e.getStatusCode().value() == 404) return "NOT_CREATED";
            throw e;
        } catch (Exception e) {
            throw new RuntimeException("Erreur statut rendition node=" + nodeId, e);
        }
    }

    /**
     * Attend que la rendition soit prête (poll toutes les 2s, timeout en ms),
     * puis retourne le contenu binaire du PDF.
     */
    public byte[] waitAndGetRendition(String nodeId, String renditionId, long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if ("CREATED".equals(getRenditionStatus(nodeId, renditionId))) {
                String url = nodes(nodeId) + "/renditions/" + renditionId + "/content";
                ResponseEntity<byte[]> resp = rest.exchange(url, HttpMethod.GET, authHeaders(), byte[].class);
                return resp.getBody();
            }
            try { Thread.sleep(2000); } catch (InterruptedException ex) { Thread.currentThread().interrupt(); break; }
        }
        throw new IllegalStateException("Rendition PDF non disponible après " + timeoutMs + "ms pour node=" + nodeId);
    }

    // -------------------------------------------------------------------------
    // Recherche et navigation
    // -------------------------------------------------------------------------

    /**
     * Cherche un dossier de type natran:application avec le même natran:app_id,
     * en excluant le nœud courant (parentId du document).
     * POST /search/versions/1/search  (AFTS)
     */
    public String findPublicationFolder(String appId, String excludeNodeId) {
        String url = baseUrl + "/api/-default-/public/search/versions/1/search";

        // ObjectMapper gère l'échappement des guillemets dans la valeur AFTS
        String aftsQuery = "=TYPE:\"natran:application\" AND =natran:app_id:\"" + appId + "\"";
        Map<String, Object> body = Collections.singletonMap(
                "query", Map.of("query", aftsQuery, "language", "afts"));

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set(HttpHeaders.AUTHORIZATION, basicAuth());

        try {
            String bodyJson = mapper.writeValueAsString(body);
            log.info("findPublicationFolder: appId='{}' excludeNodeId='{}' body={}", appId, excludeNodeId, bodyJson);
            ResponseEntity<String> resp = rest.exchange(url, HttpMethod.POST,
                    new HttpEntity<>(bodyJson, headers), String.class);
            log.info("findPublicationFolder: response={}", resp.getBody());
            JsonNode entries = mapper.readTree(resp.getBody()).path("list").path("entries");
            for (JsonNode e : entries) {
                String id = e.path("entry").path("id").asText();
                log.info("findPublicationFolder: entry id='{}' equals_exclude={}", id, id.equals(excludeNodeId));
                if (!id.equals(excludeNodeId)) return id;
            }
            log.warn("ACS search : aucun dossier natran:application trouvé pour appId='{}' (hors parent)", appId);
            return null;
        } catch (Exception e) {
            throw new RuntimeException("Erreur recherche dossier publication appId=" + appId, e);
        }
    }

    /**
     * GET /nodes/{folderId}/children?maxItems=200
     * Retourne l'id du premier enfant dont le nom correspond, ou null.
     */
    public String findChildByName(String folderId, String name) {
        String url = nodes(folderId) + "/children?maxItems=200";
        try {
            ResponseEntity<String> resp = rest.exchange(url, HttpMethod.GET, authHeaders(), String.class);
            JsonNode entries = mapper.readTree(resp.getBody()).path("list").path("entries");
            for (JsonNode e : entries) {
                JsonNode entry = e.path("entry");
                if (name.equals(entry.path("name").asText())) {
                    return entry.path("id").asText();
                }
            }
            return null;
        } catch (Exception e) {
            throw new RuntimeException("Erreur listage enfants node=" + folderId, e);
        }
    }

    // -------------------------------------------------------------------------
    // Upload / création de nœud
    // -------------------------------------------------------------------------

    /**
     * Crée un nœud avec type et métadonnées, puis upload son contenu.
     *
     * Étape 1 — POST /nodes/{parentId}/children  JSON
     *   body: { "name", "nodeType", "properties": {...natran:...} }
     *   → crée le nœud vide avec le bon type et les bonnes métadonnées
     *
     * Étape 2 — PUT /nodes/{newId}/content?majorVersion=true
     *   → attache le contenu binaire et crée la première version majeure
     *
     * Retourne le nodeId du nœud créé.
     */
    public String uploadNode(String parentId, String name, byte[] content,
                             String mimeType, boolean majorVersion,
                             String nodeType, Map<String, Object> properties) {
        // Étape 1 : créer le nœud avec type + métadonnées
        String createUrl = nodes(parentId) + "/children";
        Map<String, Object> createBody = new LinkedHashMap<>();
        createBody.put("name", name);
        createBody.put("nodeType", nodeType != null ? nodeType : "cm:content");
        if (properties != null && !properties.isEmpty()) {
            createBody.put("properties", properties);
        }

        HttpHeaders jsonHeaders = new HttpHeaders();
        jsonHeaders.setContentType(MediaType.APPLICATION_JSON);
        jsonHeaders.set(HttpHeaders.AUTHORIZATION, basicAuth());

        try {
            ResponseEntity<String> resp = rest.exchange(createUrl, HttpMethod.POST,
                    new HttpEntity<>(mapper.writeValueAsString(createBody), jsonHeaders), String.class);
            String nodeId = mapper.readTree(resp.getBody()).path("entry").path("id").asText();
            log.info("ACS nœud créé : '{}' type='{}' → node='{}'", name, nodeType, nodeId);

            // Étape 2 : uploader le contenu (crée la version 1.0)
            updateNodeContent(nodeId, content, mimeType, majorVersion, "Validé");
            return nodeId;
        } catch (HttpClientErrorException e) {
            log.error("ACS upload {} — parent='{}' name='{}'", e.getStatusCode().value(), parentId, name);
            throw e;
        } catch (Exception e) {
            throw new RuntimeException("Erreur upload ACS parent=" + parentId + " name=" + name, e);
        }
    }

    /**
     * Met à jour les propriétés d'un nœud existant.
     * PUT /nodes/{nodeId}  body: { "properties": {...} }
     */
    public void updateNodeProperties(String nodeId, Map<String, Object> properties) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set(HttpHeaders.AUTHORIZATION, basicAuth());

        try {
            Map<String, Object> body = Collections.singletonMap("properties", properties);
            rest.exchange(nodes(nodeId), HttpMethod.PUT,
                    new HttpEntity<>(mapper.writeValueAsString(body), headers), String.class);
        } catch (HttpClientErrorException e) {
            log.error("ACS updateNodeProperties {} — node='{}'", e.getStatusCode().value(), nodeId);
            throw e;
        } catch (Exception e) {
            throw new RuntimeException("Erreur update properties ACS node=" + nodeId, e);
        }
    }

    // -------------------------------------------------------------------------
    // Utilitaires privés
    // -------------------------------------------------------------------------

    private String nodes(String nodeId) {
        return baseUrl + "/api/-default-/public/alfresco/versions/1/nodes/" + nodeId;
    }

    private HttpEntity<Void> authHeaders() {
        HttpHeaders h = new HttpHeaders();
        h.set(HttpHeaders.AUTHORIZATION, basicAuth());
        return new HttpEntity<>(h);
    }

    private String basicAuth() {
        return "Basic " + Base64.getEncoder().encodeToString(
                (serviceUser + ":" + servicePassword).getBytes(StandardCharsets.UTF_8));
    }

    private String encode(String s) {
        try { return java.net.URLEncoder.encode(s, "UTF-8"); }
        catch (Exception e) { return s; }
    }
}
