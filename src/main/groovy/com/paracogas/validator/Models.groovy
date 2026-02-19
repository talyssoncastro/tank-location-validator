package com.paracogas.validator

/**
 * Represents a Salesforce delivery tank record.
 */
class SfDeliveryTank {
    String id
    String compositeID
    Integer accountNumber
    Integer locationNumber
    Double latitude
    Double longitude
    String street1
    String street2
    String city
    String state
    String postalCode

    static SfDeliveryTank fromMap(Map data) {
        def tank = new SfDeliveryTank(
            id           : data.id,
            compositeID  : data.compositeID as String,
            accountNumber: data.accountNumber,
            locationNumber: data.locationNumber,
            latitude:    data.latitude != null ? data.latitude as Double : null,
            longitude:   data.longitude != null ? data.longitude as Double : null,
            street1:     data.street1 as String,
            street2:     data.street2 as String,
            city:        data.city as String,
            state:       data.state as String,
            postalCode:  data.postalCode as String
        )

        return tank
    }

    boolean hasValidCoordinates() {
        return latitude != null && longitude != null &&
               latitude != 0.0 && longitude != 0.0
    }
}

/**
 * Represents an ADDS delivery location record.
 * ADDS now returns latitude/longitude but some records may have null values.
 */
class AddsDeliveryLocation {
    int accountNumber
    int tankNumber
    String street1
    String street2
    String city
    String state
    String postalCode
    String status
    String tankStatus
    Double latitude
    Double longitude

    static AddsDeliveryLocation fromMap(Map data) {
        return new AddsDeliveryLocation(
            accountNumber: data.accountNumber as int,
            tankNumber:    data.tankNumber as int,
            street1:       (data.street1 as String)?.trim(),
            street2:       (data.street2 as String)?.trim(),
            city:          (data.city as String)?.trim(),
            state:         (data.state as String)?.trim(),
            postalCode:    (data.postalCode as String)?.trim(),
            status:        data.status as String,
            tankStatus:    data.tankStatus as String,
            latitude:      data.latitude != null ? data.latitude as Double : null,
            longitude:     data.longitude != null ? data.longitude as Double : null
        )
    }

    /**
     * Builds the composite key that matches SF's compositeID format.
     * SF format: "accountNumber-tankNumber" e.g. "440710-1"
     */
    String getCompositeKey() {
        return "${accountNumber}-${tankNumber}"
    }

    String getFullAddress() {
        def parts = [street1, street2, city, state, postalCode].findAll { it }
        return parts.join(', ')
    }
}

/**
 * Result of comparing a single SF record against its ADDS counterpart.
 */
class ValidationResult {
    String compositeId
    String division
    MismatchReason reason
    Double sfLatitude
    Double sfLongitude
    Double addsLatitude
    Double addsLongitude
    Double distanceMeters
    String distanceMethod  // HAVERSINE or OSRM
    String sfAddress
    String addsAddress

    enum MismatchReason {
        OK,
        DISTANCE_EXCEEDED,
        NO_ADDS_RECORD,
        SF_MISSING_COORDINATES,
        ADDS_MISSING_COORDINATES
    }

    boolean isMismatch() {
        return reason != MismatchReason.OK
    }
}

/**
 * Summary for a full validation run.
 */
class ValidationSummary {
    int divisionsProcessed = 0
    int totalSfRecords = 0
    int totalAddsRecords = 0
    int totalCompared = 0
    int totalMismatches = 0
    int noAddsRecord = 0
    int sfMissingCoords = 0
    int addsMissingCoords = 0
    int distanceExceeded = 0
    int withinThreshold = 0

    List<String> mismatchedCompositeIds = []
    List<ValidationResult> allResults = []
    List<Map> divisionSummaries = []

    long durationMs = 0
}
