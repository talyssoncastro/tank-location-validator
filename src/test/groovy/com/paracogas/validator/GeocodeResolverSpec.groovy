package com.paracogas.validator

import spock.lang.Specification

class GeocodeResolverSpec extends Specification {

    def "isWithinBbox returns false for coordinates outside the bounding box"() {
        given:
        def config = new AppConfig()
        def resolver = new GeocodeResolver()
        resolver.config = config

        when:
        boolean result = resolver.isWithinBbox(-75.74172, -75.74172)

        then:
        result == false
    }
}
