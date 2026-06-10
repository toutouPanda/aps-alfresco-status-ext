package com.activiti.extension.bean;

import com.activiti.domain.idm.User;
import com.activiti.service.api.UserService;
import com.fasterxml.jackson.databind.JsonNode;
import org.activiti.engine.HistoryService;
import org.activiti.engine.delegate.DelegateExecution;
import org.activiti.engine.history.HistoricTaskInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;

@Component("setStatusValideDelegate")
public class SetStatusValideDelegate extends AbstractUpdateStatusDelegate {

    private static final String NODE_TYPE = "natran:document";
    private static final DateTimeFormatter DATE_FMT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSZ");

    @Value("${workflow.validation.taskKey:validation}")
    private String validationTaskKey;

    @Autowired
    private HistoryService historyService;

    @Autowired
    private UserService userService;

    @Override
    protected String getStatusValue() {
        return "Validé";
    }

    @Override
    protected void afterStatusUpdate(DelegateExecution execution, String nodeId, String status) {

        // 0. Résoudre le valideur (login + nom complet) et la date
        String validationDate = ZonedDateTime.now(ZoneOffset.UTC).format(DATE_FMT);
        String valideurLogin  = resolveValideurLogin(execution.getProcessInstanceId());
        String valideurNom    = resolveValideurNom(valideurLogin);

        execution.setVariable("valideur",    valideurLogin);
        execution.setVariable("valideurNom", valideurNom);
        execution.setVariable("decision", "Validé");
        log.info("[SetStatusValideDelegate] Validé par : '{}' ({}) le {}", valideurNom, valideurLogin, validationDate);

        // 1. Métadonnées du document + de son parent
        JsonNode entry    = alfrescoClient.getNodeEntry(nodeId);
        String   docName  = entry.path("name").asText();
        String   mimeType = entry.path("content").path("mimeType").asText("application/octet-stream");
        String   parentId = entry.path("parentId").asText();

        JsonNode parentEntry = alfrescoClient.getNodeEntry(parentId);
        String   appId       = parentEntry.path("properties").path("natran:app_id").asText();

        // Propriétés natran:* à répliquer + ajout valideur + date
        Map<String, Object> natranProps = extractNatranProperties(entry);
        natranProps.put("natran:validator",       valideurNom);
        natranProps.put("natran:validation_date", validationDate);

        // 2. Version majeure du document source + mise à jour métadonnées
        alfrescoClient.createMajorVersion(nodeId, "Validé");
        alfrescoClient.updateProperties(nodeId, Map.of(
                "natran:validator",       valideurNom,
                "natran:validation_date", validationDate));

        // 3. Trouver le dossier de publication
        String destinationId = alfrescoClient.findPublicationFolder(appId, parentId);
        if (destinationId == null) {
            log.warn("[SetStatusValideDelegate] Dossier de publication introuvable pour appId='{}' — publication ignorée", appId);
            return;
        }

        // 4. Obtenir le contenu PDF
        String pdfName = toPdfName(docName);
        byte[] pdfContent;
        if ("application/pdf".equals(mimeType)) {
            pdfContent = alfrescoClient.getNodeContent(nodeId);
        } else {
            alfrescoClient.requestRendition(nodeId, "pdf");
            pdfContent = alfrescoClient.waitAndGetRendition(nodeId, "pdf", 30_000);
        }

        // 5. Publier en destination (créer ou mettre à jour)
        String existingId = alfrescoClient.findChildByName(destinationId, pdfName);
        if (existingId != null) {
            alfrescoClient.updateNodeProperties(existingId, natranProps);
            alfrescoClient.updateNodeContent(existingId, pdfContent, "application/pdf", true, "Validé");
            log.info("[SetStatusValideDelegate] PDF mis à jour : node='{}'", existingId);
        } else {
            String newId = alfrescoClient.uploadNode(
                    destinationId, pdfName, pdfContent, "application/pdf", true,
                    NODE_TYPE, natranProps);
            log.info("[SetStatusValideDelegate] PDF publié : node='{}'", newId);
        }
    }

    // -------------------------------------------------------------------------

    /** Login de l'utilisateur qui a complété la tâche de validation (historique Activiti). */
    private String resolveValideurLogin(String processInstanceId) {
        HistoricTaskInstance task = historyService
                .createHistoricTaskInstanceQuery()
                .processInstanceId(processInstanceId)
                .taskDefinitionKey(validationTaskKey)
                .finished()
                .singleResult();
        if (task == null || task.getAssignee() == null) return "inconnu";
        return task.getAssignee();
    }

    /**
     * Prénom + Nom depuis le UserService APS.
     * L'assignee Activiti est l'ID numérique de l'utilisateur APS (ex: "2"),
     * pas son email — on utilise getUser(Long).
     */
    private String resolveValideurNom(String assignee) {
        if ("inconnu".equals(assignee)) return "Inconnu";
        try {
            User user = null;
            // Cas 1 : ID numérique (format habituel d'Activiti APS)
            try {
                user = userService.getUser(Long.parseLong(assignee));
            } catch (NumberFormatException nfe) {
                // Cas 2 : email (fallback si la config Activiti utilise l'email comme login)
                user = userService.findUserByEmail(assignee);
            }
            if (user == null) return assignee;
            String firstName = user.getFirstName() != null ? user.getFirstName() : "";
            String lastName  = user.getLastName()  != null ? user.getLastName()  : "";
            String fullName  = (firstName + " " + lastName).trim();
            return fullName.isEmpty() ? assignee : fullName;
        } catch (Exception e) {
            log.warn("[SetStatusValideDelegate] Impossible de résoudre le nom pour assignee='{}' : {}", assignee, e.getMessage());
            return assignee;
        }
    }

    /** "rapport.docx" → "rapport.pdf"  /  "doc.pdf" → "doc.pdf" */
    private String toPdfName(String name) {
        int dot = name.lastIndexOf('.');
        return (dot >= 0 ? name.substring(0, dot) : name) + ".pdf";
    }

    /** Extrait toutes les propriétés natran:* du nœud source. */
    private Map<String, Object> extractNatranProperties(JsonNode entry) {
        Map<String, Object> result = new LinkedHashMap<>();
        JsonNode props = entry.path("properties");
        props.fieldNames().forEachRemaining(key -> {
            if (key.startsWith("natran:")) {
                JsonNode val = props.get(key);
                result.put(key, val.isTextual() ? val.asText() : val.toString());
            }
        });
        return result;
    }
}
