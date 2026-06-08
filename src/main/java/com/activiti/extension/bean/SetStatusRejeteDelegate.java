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
        log.info("[SetStatusRejeteDelegate] Transition terminee : node='{}' mis en statut '{}'", nodeId, status);
    }
}
