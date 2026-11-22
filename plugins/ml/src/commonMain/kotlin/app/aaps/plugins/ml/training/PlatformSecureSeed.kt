// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.training

/**
 * 64 random bits from the secure random source of the platform (spec 2 step 11: never the clock,
 * never a device id). Null when the platform gave none: then no master seed is made and no run
 * starts. Never throws.
 */
internal expect fun platformSecureSeed(): Long?
