package com.paracogas.validator

import groovy.json.JsonSlurper
import groovy.util.logging.Slf4j

import java.net.HttpURLConnection
import java.net.URLEncoder

@Slf4j
class HttpClientService {

    private final JsonSlurper jsonSlurper = new JsonSlurper()

    private static final int CONNECT_TIMEOUT = 30_000
    private static final int READ_TIMEOUT    = 120_000

    /**
     * Fetches a single page of SF delivery tank records for a given division.
     *
     * GET {sfUrl}?division={division}&offset={offset}&limit={limit}
     *
     * @param baseUrl  SF endpoint base URL
     * @param division Division code
     * @param offset   Pagination offset (0-based)
     * @param limit    Page size
     * @return List of SF delivery tank records for this page
     */
    List<Map> fetchSalesforceDeliveryTanks(String baseUrl, String division, String afterId, int limit) {
        def url = "${baseUrl}?divisionId=${URLEncoder.encode(division, 'UTF-8')}" +
                "&latLongNotNull=true" +
                "&orderBy=${URLEncoder.encode("Id ASC", 'UTF-8')}" +
                "&limit=${limit}"
        if (afterId) {
            url += "&afterId=${URLEncoder.encode(afterId, 'UTF-8')}"
        }
        log.debug("SF request: GET ${url}")

        def responseText = httpGet(url)
        def parsed = jsonSlurper.parseText(responseText) as List<Map>

        log.debug("SF response: ${parsed.size()} records (afterId=${afterId ?: 'FIRST_PAGE'}, limit=${limit})")
        return parsed
    }

    /**
     * Fetches ADDS delivery location records for the given account numbers.
     *
     * GET {addsUrl}?accountNumbers=1234,5678,9012
     *
     * @param baseUrl        ADDS endpoint base URL
     * @param accountNumbers List of account numbers to query
     * @return List of ADDS location records (includes lat/long, some may be null)
     */
    List<Map> fetchAddsLocations(String baseUrl, List<String> accountNumbers) {
        def accountNumbersCsv = accountNumbers.join(',')
        def url = "${baseUrl}?accountNumbers=${URLEncoder.encode(accountNumbersCsv, 'UTF-8')}"
        log.debug("ADDS request: GET ${url} (${accountNumbers.size()} accounts)")

        def responseText = httpGet(url)
        def parsed = jsonSlurper.parseText(responseText) as List<Map>

        log.debug("ADDS response: ${parsed.size()} tank records")
        return parsed
    }

    // ─── HTTP helpers ────────────────────────────────────────────────────────

    private String httpGet(String urlString) {
        HttpURLConnection conn = null
        try {
            def url = new URL(urlString)
            conn = url.openConnection() as HttpURLConnection
            conn.requestMethod = 'GET'
            conn.setRequestProperty('Content-Type', 'application/json')
            conn.setRequestProperty('Accept', 'application/json')
            conn.connectTimeout = CONNECT_TIMEOUT
            conn.readTimeout = READ_TIMEOUT

            int status = conn.responseCode
            if (status != 200) {
                def errorBody = conn.errorStream?.text ?: 'No error body'
                throw new RuntimeException("GET ${urlString} returned HTTP ${status}: ${errorBody}")
            }

            return conn.inputStream.text
        } finally {
            conn?.disconnect()
        }
    }
}
