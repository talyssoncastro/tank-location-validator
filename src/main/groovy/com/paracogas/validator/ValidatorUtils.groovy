package com.paracogas.validator

class ValidatorUtils {

    static Double safeDouble(Object value) {
        if (value == null) return null
        def str = value.toString().trim()
        if (str.isEmpty()) return null
        try {
            return str as double
        } catch (NumberFormatException e) {
            return null
        }
    }

}
