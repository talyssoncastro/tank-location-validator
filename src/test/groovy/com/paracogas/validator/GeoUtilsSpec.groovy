package com.paracogas.validator

import spock.lang.Specification
import spock.lang.Unroll

class GeoUtilsSpec extends Specification {

    @Unroll
    def "haversine distance between (#lat1, #lon1) and (#lat2, #lon2) should be approximately #expectedMeters meters"() {
        when:
        double distance = GeoUtils.haversineDistance(lat1, lon1, lat2, lon2)

        then:
        Math.abs(distance - expectedMeters) < tolerance

        where:
        lat1      | lon1      | lat2      | lon2      | expectedMeters | tolerance | description
        // Same point → 0 meters
        41.98072  | -71.56777 | 41.98072  | -71.56777 | 0.0            | 0.1       | "same point"

        // ~100m apart (within threshold)
        41.98072  | -71.56777 | 41.98162  | -71.56777 | 100.0          | 5.0       | "~100m north"

        // ~300m apart (boundary)
        41.98072  | -71.56777 | 41.98342  | -71.56777 | 300.0          | 10.0      | "~300m north"

        // ~1km apart (beyond threshold)
        41.98072  | -71.56777 | 41.98972  | -71.56777 | 1000.0         | 15.0      | "~1km north"

        // NYC to Boston ≈ 306km
        40.7128   | -74.0060  | 42.3601   | -71.0589  | 306_000.0      | 5000.0    | "NYC to Boston"
    }

    def "300 meter threshold boundary test"() {
        given: "two points exactly at the threshold"
        double lat1 = 41.98072
        double lon1 = -71.56777

        when: "point is 200m away (within threshold)"
        double lat2_within = lat1 + (200.0 / 111_320.0)  // ~200m north
        double distWithin = GeoUtils.haversineDistance(lat1, lon1, lat2_within, lon1)

        then:
        distWithin < 300.0

        when: "point is 400m away (beyond threshold)"
        double lat2_beyond = lat1 + (400.0 / 111_320.0)  // ~400m north
        double distBeyond = GeoUtils.haversineDistance(lat1, lon1, lat2_beyond, lon1)

        then:
        distBeyond > 300.0
    }
}
