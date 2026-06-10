package com.activiti.extension.bean;

import com.activiti.domain.runtime.RelatedContent;
import com.activiti.repository.runtime.RelatedContentRepository;
import org.activiti.engine.delegate.DelegateExecution;
import org.activiti.engine.delegate.JavaDelegate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;

public abstract class AbstractUpdateStatusDelegate implements JavaDelegate {

    protected final Logger log = LoggerFactory.getLogger(getClass());

    protected static final String STATUS_PROPERTY = "natran:status";

    @Value("${alfresco.nodeId.variable:alfrescoNodeId}")
    private String nodeIdVariable;

    @Autowired
    protected AlfrescoRestClient alfrescoClient;

    @Autowired
    private RelatedContentRepository relatedContentRepository;

    protected abstract String getStatusValue();

    @Override
    public void execute(DelegateExecution execution) {
        String pid = execution.getProcessInstanceId();
        String status = getStatusValue();

        log.info("[{}] process={} statut='{}'", getClass().getSimpleName(), pid, status);

        String nodeId = resolveNodeId(execution);
        if (nodeId == null) {
            throw new IllegalStateException(
                "Impossible de resoudre le nodeId Alfresco pour le process " + pid +
                ". Verifier que le document est un contenu Alfresco (pas un upload local).");
        }

        beforeStatusUpdate(execution, nodeId, status);

        alfrescoClient.updateProperty(nodeId, STATUS_PROPERTY, status);
        log.info("[{}] {} = '{}' sur node={}", getClass().getSimpleName(), STATUS_PROPERTY, status, nodeId);

        afterStatusUpdate(execution, nodeId, status);
    }

    /** Hook pré-MAJ. No-op par défaut. Surcharger pour valider avant d'écrire le statut. */
    protected void beforeStatusUpdate(DelegateExecution execution, String nodeId, String status) {}

    /** Hook post-MAJ. No-op par défaut. */
    protected void afterStatusUpdate(DelegateExecution execution, String nodeId, String status) {}

    // -------------------------------------------------------------------------

    private String resolveNodeId(DelegateExecution execution) {
        String pid = execution.getProcessInstanceId();

        // Strategie 1 : tous les documents attaches au process (tous champs, tous types)
        try {
            Page<RelatedContent> page = relatedContentRepository
                    .findAllContentByProcessInstanceId(pid, PageRequest.of(0, 50));

            for (RelatedContent rc : page.getContent()) {
                String sourceId = rc.getSourceId();
                if (sourceId != null && !sourceId.isBlank()) {
                    String uuid = extractUuid(sourceId);
                    log.info("[{}] nodeId resolu via RelatedContent : {}", getClass().getSimpleName(), uuid);
                    return uuid;
                }
            }
        } catch (Exception e) {
            log.warn("[{}] RelatedContentRepository indisponible : {}", getClass().getSimpleName(), e.getMessage());
        }

        // Strategie 2 : variable de process (fallback)
        Object value = execution.getVariable(nodeIdVariable);
        if (value == null) value = execution.getVariableLocal(nodeIdVariable);
        if (value == null) {
            log.error("[{}] nodeId introuvable — process={}", getClass().getSimpleName(), pid);
            return null;
        }

        String raw = value.toString().trim();
        return raw.isBlank() ? null : extractUuid(raw);
    }

    /**
     * Extrait l'UUID depuis :
     *   workspace://SpacesStore/<uuid>     → <uuid>
     *   <uuid>;1.0@<store>                → <uuid>
     *   <uuid>                            → <uuid>
     */
    private String extractUuid(String nodeRef) {
        String uuid = nodeRef;
        int slash = uuid.lastIndexOf('/');
        if (slash >= 0) uuid = uuid.substring(slash + 1);
        int semi = uuid.indexOf(';');
        if (semi >= 0) uuid = uuid.substring(0, semi);
        return uuid;
    }
}
