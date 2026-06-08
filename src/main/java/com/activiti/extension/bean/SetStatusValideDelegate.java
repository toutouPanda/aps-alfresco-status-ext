package com.activiti.extension.bean;

import com.fasterxml.jackson.databind.JsonNode;
import org.activiti.engine.delegate.DelegateExecution;
import org.springframework.stereotype.Component;

@Component("setStatusValideDelegate")
public class SetStatusValideDelegate extends AbstractUpdateStatusDelegate {

    @Override
    protected String getStatusValue() {
        return "Validé";
    }

    @Override
    protected void afterStatusUpdate(DelegateExecution execution, String nodeId, String status) {

        // 1. Métadonnées du document + de son parent
        JsonNode entry    = alfrescoClient.getNodeEntry(nodeId);
        String   docName  = entry.path("name").asText();
        String   mimeType = entry.path("content").path("mimeType").asText("application/octet-stream");
        String   parentId = entry.path("parentId").asText();

        JsonNode parentEntry = alfrescoClient.getNodeEntry(parentId);
        String   appId       = parentEntry.path("properties").path("natran:app_id").asText();

        // 2. Version majeure du document source
        alfrescoClient.createMajorVersion(nodeId, "Valide");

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
            alfrescoClient.updateNodeContent(existingId, pdfContent, "application/pdf", true, "Valide");
            log.info("[SetStatusValideDelegate] PDF mis à jour : node='{}'", existingId);
        } else {
            String newId = alfrescoClient.uploadNode(destinationId, pdfName, pdfContent, "application/pdf", true);
            log.info("[SetStatusValideDelegate] PDF publié : node='{}'", newId);
        }
    }

    /** "rapport.docx" → "rapport.pdf"  /  "doc.pdf" → "doc.pdf" */
    private String toPdfName(String name) {
        int dot = name.lastIndexOf('.');
        return (dot >= 0 ? name.substring(0, dot) : name) + ".pdf";
    }
}
