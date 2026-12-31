package com.unboundid.ldap.sdk;

/** Stands for UnboundID's class of the same name. */
public class SearchRequest {

    void process(LDAPConnection connection) {
        connection.sendMessage("search");
    }
}
