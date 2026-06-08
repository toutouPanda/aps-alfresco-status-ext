package com.activiti.extension.bean;

import com.activiti.domain.idm.Group;
import com.activiti.service.api.GroupService;
import com.fasterxml.jackson.databind.JsonNode;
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
    protected void afterStatusUpdate(DelegateExecution execution, String nodeId, String status) {
        JsonNode entry = alfrescoClient.getNodeEntry(nodeId);
        String emitter = entry.path("properties").path("natran:emitter").asText("");

        String entityName;
        if ("Natran".equals(emitter)) {
            entityName = "CAPGEMINI";
        } else if ("CAPGEMINI".equals(emitter)) {
            String parentId = entry.path("parentId").asText();
            JsonNode parentEntry = alfrescoClient.getNodeEntry(parentId);
            String appType = parentEntry.path("properties").path("natran:app_type").asText("");
            entityName = "NATRAN".equals(appType) ? "CAPGEMINI" : "NATRAN";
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
