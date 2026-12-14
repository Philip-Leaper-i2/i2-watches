package com.i2group.ps.watch;

import javax.naming.Context;
import javax.naming.InitialContext;
import javax.naming.NamingException;
import javax.sql.DataSource;

/**
 * Looks up the Information Store data source of the i2 Analyze web application.
 */
final class InfoStore {
    private static final String ENVIRONMENT_NAME = "java:comp/env";
    private static final String INFO_STORE_NAME = "ds/InfoStore";

    private InfoStore() {
    }

    static DataSource lookupDataSource() {
        try {
            // CDI injection does not work inside i2 Analyze, so the data source is looked up explicitly.
            final Context environment = (Context) new InitialContext().lookup(ENVIRONMENT_NAME);
            return (DataSource) environment.lookup(INFO_STORE_NAME);
        } catch (final NamingException ex) {
            throw new IllegalStateException("Failed to look up data source " + INFO_STORE_NAME + ".", ex);
        }
    }
}
