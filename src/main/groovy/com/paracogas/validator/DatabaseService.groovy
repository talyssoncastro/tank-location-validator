package com.paracogas.validator

import groovy.sql.Sql
import groovy.util.logging.Slf4j

@Slf4j
class DatabaseService {

    private final AppConfig config

    DatabaseService(AppConfig config) {
        this.config = config
    }

    /**
     * Retrieves all active divisions from the delivery_routing database.
     * Adjust the query to match your actual table and column names.
     */
    List<String> getAllDivisions() {
        log.info("Querying divisions from delivery_routing DB...")
        def divisions = []

        def sql = Sql.newInstance(config.dbUrl, config.dbUser, config.dbPassword, 'com.mysql.cj.jdbc.Driver')
        try {
            // ══════════════════════════════════════════════════════════════════
            // TODO: Adjust this query to match your actual schema
            // ══════════════════════════════════════════════════════════════════
            sql.eachRow("""
                SELECT DISTINCT id 
                FROM divisions 
                WHERE is_active = 1 
                ORDER BY id
            """) { row ->
                divisions << (row.id as String)
            }
        } finally {
            sql.close()
        }

        log.info("Found ${divisions.size()} division(s): ${divisions}")
        return divisions
    }
}
