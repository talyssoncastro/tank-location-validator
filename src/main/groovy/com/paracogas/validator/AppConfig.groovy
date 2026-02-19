package com.paracogas.validator

import groovy.util.logging.Slf4j

@Slf4j
class AppConfig {

    final String dbUrl
    final String dbUser
    final String dbPassword

    final String sfEndpointUrl
    final String addsEndpointUrl

    final boolean sslTrustAll

    final double distanceThresholdMeters
    final int sfPageSize
    final String outputFile
    final String environment

    // Distance calculation method
    final DistanceMethod distanceMethod
    final String osrmUrl
    final String osrmProfile
    final boolean osrmFallbackToHaversine

    final double bboxNorth
    final double bboxSouth
    final double bboxEast
    final double bboxWest

    enum DistanceMethod {
        HAVERSINE, OSRM
    }

    AppConfig() {
        def props = new Properties()

        // Load from classpath
        def stream = getClass().getResourceAsStream('/application.properties')
        if (stream) {
            props.load(stream)
            log.info("Loaded configuration from classpath: application.properties")
        }

        // Override with external file if it exists (for IntelliJ / local dev)
        def externalFile = new File('application.properties')
        if (externalFile.exists()) {
            externalFile.withInputStream { props.load(it) }
            log.info("Overridden with external config: ${externalFile.absolutePath}")
        }

        this.dbUrl     = props.getProperty('db.url', 'jdbc:mysql://localhost:3306/delivery_routing')
        this.dbUser    = props.getProperty('db.user', 'root')
        this.dbPassword = props.getProperty('db.password', '')

        this.sfEndpointUrl   = props.getProperty('sf.endpoint.url', 'http://localhost:8081/api/v1/delivery-tanks')
        this.addsEndpointUrl = props.getProperty('adds.endpoint.url', 'http://localhost:8082/api/v1/adds/locations')

        this.sslTrustAll = (props.getProperty('ssl.trust.all', 'false') as boolean)
        if (sslTrustAll) {
            SslUtils.applyGlobalTrustAll()
        }

        this.distanceThresholdMeters = (props.getProperty('validation.distance.threshold.meters', '300') as double)
        this.sfPageSize = (props.getProperty('sf.page.size', '200') as int)
        this.outputFile = props.getProperty('output.file', './output/validation-results.csv')
        this.environment = props.getProperty('app.environment', 'UAT').toUpperCase().trim()

        this.bboxNorth = (props.getProperty('bbox.north', '45.31') as double)
        this.bboxSouth = (props.getProperty('bbox.south', '38.93') as double)
        this.bboxEast = (props.getProperty('bbox.east', '-69.93') as double)
        this.bboxWest = (props.getProperty('bbox.west', '-80.52') as double)

        // Distance method
        def methodStr = props.getProperty('distance.method', 'HAVERSINE').toUpperCase().trim()
        this.distanceMethod = DistanceMethod.valueOf(methodStr)

        // OSRM config
        this.osrmUrl = props.getProperty('osrm.url', 'http://localhost:5000')
        this.osrmProfile = props.getProperty('osrm.profile', 'car')
        this.osrmFallbackToHaversine = (props.getProperty('osrm.fallback.to.haversine', 'true') as boolean)

        log.info("Config → DB: ${dbUrl}, SF: ${sfEndpointUrl}, ADDS: ${addsEndpointUrl}")
        log.info("Config → Threshold: ${distanceThresholdMeters}m, Method: ${distanceMethod}" +
                 (distanceMethod == DistanceMethod.OSRM ? ", OSRM: ${osrmUrl}/${osrmProfile}, fallback: ${osrmFallbackToHaversine}" : ""))
    }
}
