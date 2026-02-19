package com.paracogas.validator

import spock.lang.Specification

class DistanceServiceSpec extends Specification {

    def "Haversine mode calculates straight-line distance"() {
        given:
        def config = Mock(AppConfig) {
            getDistanceMethod() >> AppConfig.DistanceMethod.HAVERSINE
        }
        def service = new DistanceService(config)

        when: "two points ~100m apart"
        def result = service.calculateDistance(41.98072, -71.56777, 41.98162, -71.56777)

        then:
        result.method == 'HAVERSINE'
        result.distanceMeters > 90 && result.distanceMeters < 110
        result.drivingDurationSeconds == null
        service.haversineCount == 1
        service.osrmCount == 0
    }

    def "Haversine mode returns 0 for same point"() {
        given:
        def config = Mock(AppConfig) {
            getDistanceMethod() >> AppConfig.DistanceMethod.HAVERSINE
        }
        def service = new DistanceService(config)

        when:
        def result = service.calculateDistance(41.98072, -71.56777, 41.98072, -71.56777)

        then:
        result.distanceMeters == 0.0
        result.method == 'HAVERSINE'
    }

    def "OSRM mode falls back to Haversine when OSRM is unavailable and fallback is enabled"() {
        given:
        def config = Mock(AppConfig) {
            getDistanceMethod() >> AppConfig.DistanceMethod.OSRM
            getOsrmUrl() >> 'http://localhost:99999'  // unreachable
            getOsrmProfile() >> 'car'
            getOsrmFallbackToHaversine() >> true
        }
        def service = new DistanceService(config)

        when:
        def result = service.calculateDistance(41.98072, -71.56777, 41.98162, -71.56777)

        then:
        result.method == 'HAVERSINE_FALLBACK'
        result.distanceMeters > 90 && result.distanceMeters < 110
        service.osrmErrorCount == 1
        service.osrmFallbackCount == 1
    }

    def "OSRM mode throws when OSRM is unavailable and fallback is disabled"() {
        given:
        def config = Mock(AppConfig) {
            getDistanceMethod() >> AppConfig.DistanceMethod.OSRM
            getOsrmUrl() >> 'http://localhost:99999'
            getOsrmProfile() >> 'car'
            getOsrmFallbackToHaversine() >> false
        }
        def service = new DistanceService(config)

        when:
        service.calculateDistance(41.98072, -71.56777, 41.98162, -71.56777)

        then:
        thrown(RuntimeException)
        service.osrmErrorCount == 1
        service.osrmFallbackCount == 0
    }
}
