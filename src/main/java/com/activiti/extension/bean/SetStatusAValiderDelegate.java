package com.activiti.extension.bean;

import com.activiti.domain.idm.Group;
import com.activiti.service.api.GroupService;
import com.fasterxml.jackson.databind.JsonNode;
import org.activiti.engine.ActivitiException;
import org.activiti.engine.delegate.DelegateExecution;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.List;

@Component("setStatusAValiderDelegate")
public class SetStatusAValiderDelegate extends AbstractUpdateStatusDelegate {

    @Autowired
    private GroupService groupService;

    @Override
    protected String getStatusValue() {
        return "A valider";
    }

    @Override
    protected void beforeStatusUpdate(DelegateExecution execution, String nodeId, String status) {
        JsonNode props       = alfrescoClient.getNodeEntry(nodeId).path("properties");
        String emitter       = props.path("natran:emitter").asText("");
        String applicationId = props.path("natran:application_id").asText("");
        String docType       = props.path("natran:doc_type").asText("");
        String currentStatus = props.path("natran:status").asText("");

        validateMetadata(nodeId, emitter, applicationId, docType, currentStatus);
    }

    @Override
    protected void afterStatusUpdate(DelegateExecution execution, String nodeId, String status) {
        JsonNode entry       = alfrescoClient.getNodeEntry(nodeId);
        JsonNode props       = entry.path("properties");
        String docName       = entry.path("name").asText();
        String emitter       = props.path("natran:emitter").asText("");
        String applicationId = props.path("natran:application_id").asText("");

        // Variables EL pour les titres de tâches : ${nomDocument}, ${docApplication}
        execution.setVariable("nomDocument",    docName);
        execution.setVariable("docApplication", applicationId);

        String entityName;
        if ("Natran".equals(emitter)) {
            entityName = "CAPGEMINI";
        } else if ("Capgemini".equals(emitter)) {
            String parentId = entry.path("parentId").asText();
            JsonNode parentEntry = alfrescoClient.getNodeEntry(parentId);
            String appType = parentEntry.path("properties").path("natran:app_type").asText("");
            entityName = "Natran".equals(appType) ? "NATRAN" : "CAPGEMINI";
        } else {
            entityName = "NATRAN";
        }

        String nomValideur   = "VALIDEUR_" + entityName;
        String nomSecondaire = "VALIDEUR_" + ("CAPGEMINI".equals(entityName) ? "NATRAN" : "CAPGEMINI");

        // APS candidateGroups attend l'ID numérique Long du groupe (pas le nom)
        // car le listener interne sendGroupNotification fait Long.valueOf(id)
        execution.setVariable("groupeValideur",   resolveGroupId(nomValideur));
        execution.setVariable("groupeSecondaire", resolveGroupId(nomSecondaire));

        log.info("[SetStatusAValiderDelegate] groupeValideur={} groupeSecondaire={}", nomValideur, nomSecondaire);
    }

    /**
     * Vérifie les prérequis métier avant de lancer le workflow.
     * Lève une ActivitiException (type natif Activiti — bloque le process) si :
     *   - natran:application_id, natran:emitter ou natran:doc_type sont nuls/vides
     *   - natran:status vaut déjà "A valider" ou "Archivé"
     */
    private void validateMetadata(String nodeId, String emitter, String applicationId,
                                   String docType, String currentStatus) {
        StringBuilder errors = new StringBuilder();

        if (applicationId.isBlank())
            errors.append("natran:application_id manquant; ");
        if (emitter.isBlank())
            errors.append("natran:emitter manquant; ");
        if (docType.isBlank())
            errors.append("natran:doc_type manquant; ");
        if ("A valider".equals(currentStatus))
            errors.append("document déjà en statut 'A valider'; ");
        if ("Archivé".equals(currentStatus))
            errors.append("document archivé, workflow impossible; ");

        if (errors.length() > 0) {
            String msg = "[SetStatusAValiderDelegate] Validation échouée pour node='" + nodeId
                    + "' : " + errors.toString().stripTrailing().replaceAll(";$", "");
            log.error(msg);
            throw new RuntimeException(msg);
        }
    }

    /**
     * Résout l'ID numérique Long d'un groupe APS par son nom.
     * tenantId=1L : valeur standard en installation mono-tenant.
     */
    private String resolveGroupId(String groupName) {
        List<Group> groups = groupService.getGroupByNameAndTenantId(groupName, 1L);
        if (groups == null || groups.isEmpty()) {
            log.warn("[SetStatusAValiderDelegate] Groupe '{}' introuvable — verifier Identity Management > Groups", groupName);
            return groupName;
        }
        String id = String.valueOf(groups.get(0).getId());
        log.info("[SetStatusAValiderDelegate] Groupe '{}' → id={}", groupName, id);
        return id;
    }
}
