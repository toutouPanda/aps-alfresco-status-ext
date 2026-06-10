package com.activiti.extension.bean;

import org.activiti.engine.delegate.DelegateExecution;
import org.springframework.stereotype.Component;

@Component("setStatusRejeteDelegate")
public class SetStatusRejeteDelegate extends AbstractUpdateStatusDelegate {

    @Override
    protected String getStatusValue() {
        return "Rejeté";
    }

    @Override
    protected void afterStatusUpdate(DelegateExecution execution, String nodeId, String status) {
        alfrescoClient.createMajorVersion(nodeId, "Rejeté");
        execution.setVariable("decision", "Refusé");
        log.info("[SetStatusRejeteDelegate] Version majeure créée (Rejeté) : node='{}'", nodeId);
    }
}
