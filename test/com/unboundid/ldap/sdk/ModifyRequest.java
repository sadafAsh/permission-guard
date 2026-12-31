package com.unboundid.ldap.sdk;

/** Stands for UnboundID's class of the same name. */
public class ModifyRequest {

    void process(LDAPConnection connection) {
        connection.sendMessage("change");
    }

    void processAsync(LDAPConnection connection) {
        connection.sendMessage("change");
    }
}
