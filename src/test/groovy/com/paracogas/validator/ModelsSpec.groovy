package com.paracogas.validator

import spock.lang.Specification

class ModelsSpec extends Specification {

    def "SfDeliveryTank parses compositeID correctly"() {
        given:
        def data = [
            compositeID: "440710-1",
            latitude: 41.98072,
            longitude: -71.56777,
            street1: "4 BOURGET CT",
            street2: null,
            city: "N SMITHFIELD",
            state: "RI",
            postalCode: "02896"
        ]

        when:
        def tank = SfDeliveryTank.fromMap(data)

        then:
        tank.compositeID == "440710-1"
        tank.accountNumber == "440710"
        tank.tankNumber == "1"
        tank.latitude == 41.98072
        tank.longitude == -71.56777
        tank.hasValidCoordinates()
    }

    def "SfDeliveryTank detects missing coordinates"() {
        when:
        def tank = SfDeliveryTank.fromMap([compositeID: "123-1", latitude: null, longitude: null])

        then:
        !tank.hasValidCoordinates()
    }

    def "SfDeliveryTank detects zero coordinates as invalid"() {
        when:
        def tank = SfDeliveryTank.fromMap([compositeID: "123-1", latitude: 0.0, longitude: 0.0])

        then:
        !tank.hasValidCoordinates()
    }

    def "AddsDeliveryLocation parses and builds composite key"() {
        given:
        def data = [
            accountNumber: 440710,
            tankNumber: 1,
            street1: "143 HIGHLAND DRIVE",
            street2: "",
            city: "CORTLANDT MANOR",
            state: "NY",
            postalCode: "00000     ",
            status: "A",
            tankStatus: "A",
            latitude: 41.2345,
            longitude: -73.9876
        ]

        when:
        def adds = AddsDeliveryLocation.fromMap(data)

        then:
        adds.accountNumber == 440710
        adds.tankNumber == 1
        adds.compositeKey == "440710-1"
        adds.street1 == "143 HIGHLAND DRIVE"
        adds.city == "CORTLANDT MANOR"
        adds.postalCode == "00000"  // trimmed
        adds.latitude == 41.2345
        adds.longitude == -73.9876
    }

    def "AddsDeliveryLocation handles null lat/long"() {
        given:
        def data = [
            accountNumber: 3126,
            tankNumber: 2,
            street1: "143 HIGHLAND DRIVE",
            city: "CORTLANDT MANOR",
            state: "NY",
            postalCode: "10567",
            status: "A",
            tankStatus: "A",
            latitude: null,
            longitude: null
        ]

        when:
        def adds = AddsDeliveryLocation.fromMap(data)

        then:
        adds.compositeKey == "3126-2"
        adds.latitude == null
        adds.longitude == null
    }

    def "AddsDeliveryLocation composite key matches SF compositeID format"() {
        given:
        def sfTank = SfDeliveryTank.fromMap([
            compositeID: "440710-1",
            latitude: 41.98072,
            longitude: -71.56777
        ])

        def addsLoc = AddsDeliveryLocation.fromMap([
            accountNumber: 440710,
            tankNumber: 1,
            street1: "143 HIGHLAND DRIVE",
            city: "CORTLANDT MANOR",
            state: "NY",
            postalCode: "10567"
        ])

        expect:
        sfTank.compositeID == addsLoc.compositeKey
    }
}
