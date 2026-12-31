package com.unboundid.ldap.sdk;

import java.util.ArrayList;
import java.util.List;

/** Stands for UnboundID's class of the same name. */
public class LDAPConnection {

    /** What was put into the connection's buffer. */
    public final List<String> buffer = new ArrayList<>();

    public void modify(ModifyRequest request) {
        request.process(this);
    }

    public void asyncModify(ModifyRequest request) {
        request.processAsync(this);
    }

    public void search(SearchRequest request) {
        request.process(this);
    }

    public void processExtendedOperation(String request) {
        sendMessage(request);
    }

    void sendMessage(String message) {
        buffer.add(message);
    }
}
