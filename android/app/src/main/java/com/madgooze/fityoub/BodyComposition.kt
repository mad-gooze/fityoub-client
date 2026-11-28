package com.madgooze.fityoub

import kotlin.math.ln

object BodyComposition {
    data class Reading(val fatPercent: Double, val musclePercent: Double, val waterPercent: Double)

    fun read(
        kg: Double,
        age: Int,
        heightCm: Int,
        male: Boolean,
        caucasian: Boolean,
        impedance: ScaleSession.Impedance,
    ): Reading? {
        return if (caucasian) {
            val resistance = resistance50(impedance) ?: return null
            caucasian(kg, age, heightCm, male, resistance)
        } else {
            asian(kg, age, heightCm, impedance)
        }
    }

    private fun resistance50(impedance: ScaleSession.Impedance): Double? {
        if (!impedance.complete()) return null
        val z20 = ohms(impedance.z20) ?: return null
        val z100 = ohms(impedance.z100) ?: return null
        val at20 = wholeBody(z20)
        val at100 = wholeBody(z100)
        val fraction = ln(50.0 / 20.0) / ln(100.0 / 20.0)
        val at50 = at20 + (at100 - at20) * fraction
        if (at50 !in 200.0..1500.0) return null
        return at50
    }

    private fun ohms(encoded: Map<String, Long>): Map<String, Double>? {
        val parts = listOf("rightArm", "leftArm", "trunk", "rightLeg", "leftLeg")
        val decoded = parts.associateWith { part ->
            decode(encoded[part] ?: return null) / 10.0
        }
        if (!segmentOk(decoded.getValue("trunk"), 5.0, 100.0)) return null
        for (part in listOf("rightArm", "leftArm", "rightLeg", "leftLeg")) {
            if (!segmentOk(decoded.getValue(part), 100.0, 700.0)) return null
        }
        return decoded
    }

    private fun wholeBody(ohm: Map<String, Double>): Double {
        val right = ohm.getValue("rightArm") + ohm.getValue("trunk") + ohm.getValue("rightLeg")
        val left = ohm.getValue("leftArm") + ohm.getValue("trunk") + ohm.getValue("leftLeg")
        return (right + left) / 2.0
    }

    private fun caucasian(kg: Double, age: Int, heightCm: Int, male: Boolean, resistance: Double): Reading? {
        if (kg !in 30.0..200.0 || age !in 12..94 || heightCm !in 120..220) return null
        val index = heightCm.toDouble() * heightCm / resistance
        val waterKg = if (male) {
            1.203 + 0.449 * index + 0.176 * kg
        } else {
            3.747 + 0.450 * index + 0.113 * kg
        }
        val fatFreeKg = if (male) {
            -10.68 + 0.65 * index + 0.26 * kg + 0.02 * resistance
        } else {
            -9.53 + 0.69 * index + 0.17 * kg + 0.02 * resistance
        }
        if (fatFreeKg <= 0 || waterKg <= 0) return null
        if (fatFreeKg >= kg || waterKg >= fatFreeKg) return null
        val fat = (kg - fatFreeKg) / kg * 100.0
        val muscle = leanPercent(round((waterKg * 10.0).toFloat()), kg)
        val water = waterKg / kg * 100.0
        if (fat !in 1.0..75.0 || muscle !in 1.0..90.0 || water !in 1.0..90.0) return null
        return Reading(fat, muscle, water)
    }

    private fun asian(kg: Double, age: Int, heightCm: Int, impedance: ScaleSession.Impedance): Reading? {
        if (!impedance.complete() || kg <= 0 || age !in 0..255 || heightCm !in 0..255) return null
        val height = heightCm.toLong()
        if (((height - 90) and 0xff) > 130) return null
        if (age > 99) return null
        val weight = (kg.toFloat() * 10f).toInt()
        if (weight < 100 || weight > 2000) return null
        val rightArm20 = decoded(impedance.z20, "rightArm") ?: return null
        val leftArm20 = decoded(impedance.z20, "leftArm") ?: return null
        val trunk20 = decoded(impedance.z20, "trunk") ?: return null
        val rightLeg20 = decoded(impedance.z20, "rightLeg") ?: return null
        val leftLeg20 = decoded(impedance.z20, "leftLeg") ?: return null
        val rightArm100 = decoded(impedance.z100, "rightArm") ?: return null
        val leftArm100 = decoded(impedance.z100, "leftArm") ?: return null
        val trunk100 = decoded(impedance.z100, "trunk") ?: return null
        val rightLeg100 = decoded(impedance.z100, "rightLeg") ?: return null
        val leftLeg100 = decoded(impedance.z100, "leftLeg") ?: return null
        if (!tenthsOk(trunk20, 50, 0x3b6) || !tenthsOk(trunk100, 50, 0x3b6)) return null
        if (listOf(rightArm20, leftArm20, rightLeg20, leftLeg20, rightArm100, leftArm100, rightLeg100, leftLeg100)
                .any { !tenthsOk(it, 1000, 6000) }
        ) return null
        val arms20 = (rightArm20 + leftArm20).toFloat()
        val legs20 = (rightLeg20 + leftLeg20).toFloat()
        val arms100 = (rightArm100 + leftArm100).toFloat()
        val legs100 = (rightLeg100 + leftLeg100).toFloat()
        val trunk20Adjusted = trunc(trunk20.toFloat() * k04 + k48 + arms20 * k006 + legs20 * k012)
        val trunk100Adjusted = trunc(trunk100.toFloat() * k04 + k48 + arms100 * k006 + legs100 * k012)
        val heightF = height.toFloat()
        val heightM2 = heightF * heightF / 10000f
        val weightF = weight.toFloat()
        val bmi = trunc(weightF / heightM2)
        var raw = heightM2 * kHeight2
        raw += heightF * kHeight
        raw += kConstant
        raw += weightF * kWeight
        raw += heightM2 * kTrunk20 / trunk20Adjusted.toFloat()
        raw += heightM2 * kTrunk100 / trunk100Adjusted.toFloat()
        raw += heightM2 * kArms20 / arms20
        raw += heightM2 * kLegs20 / legs20
        raw += heightM2 * kArms100 / arms100
        raw += heightM2 * kLegs100 / legs100
        raw += bmi.toFloat() * kBmi
        var water = raw
        val waterHi = round(weightF * kWaterHi).toFloat()
        val waterLo = round(weightF * kWaterLo).toFloat()
        if (water > waterHi) water = waterHi
        if (water < waterLo) water = waterLo
        val waterTenths = round(water)
        var fatFree = round(water / kWaterShare)
        val fatFreeCap = round(weightF * kFatFreeCap)
        if (fatFree > fatFreeCap) fatFree = fatFreeCap
        val fatTenths = weight - fatFree
        if (weight <= 0) return null
        val fat = fatTenths * 1000 / weight / 10.0
        val muscle = leanPercent(waterTenths, kg)
        val waterPercent = waterTenths / 10.0 / kg * 100.0
        if (fat !in 1.0..75.0 || muscle !in 1.0..90.0 || waterPercent !in 1.0..90.0) return null
        return Reading(fat, muscle, waterPercent)
    }

    private fun decoded(encoded: Map<String, Long>, part: String): Long? {
        val raw = encoded[part] ?: return null
        return decode(raw)
    }

    private fun tenthsOk(value: Long, low: Long, span: Long) = (value - low) in 0..span

    private fun leanPercent(waterTenths: Int, kg: Double): Double {
        val protein = trunc(round(waterTenths.toFloat() * kProtein).toFloat() + kProteinOffset)
        return (protein + waterTenths) / 10.0 / kg * 100.0
    }

    private fun trunc(value: Float) = value.toInt()

    private fun round(value: Float) = (value + 0.5f).toInt()

    private val k04 = Float.fromBits(0x3ecccccd)
    private val k006 = Float.fromBits(0x3bc49ba6)
    private val k012 = Float.fromBits(0x3c449ba6)
    private val k48 = Float.fromBits(0x42400000)
    private val kHeight = Float.fromBits(0xc0c4dd2f.toInt())
    private val kTrunk20 = Float.fromBits(0xc5516000.toInt())
    private val kTrunk100 = Float.fromBits(0x4605c000)
    private val kArms20 = Float.fromBits(0xc708e000.toInt())
    private val kLegs20 = Float.fromBits(0xc948bc20.toInt())
    private val kArms100 = Float.fromBits(0x48821b80)
    private val kLegs100 = Float.fromBits(0x49451520)
    private val kHeight2 = Float.fromBits(0x43493893)
    private val kWeight = Float.fromBits(0x3e7be76d)
    private val kConstant = Float.fromBits(0x4407af1b)
    private val kBmi = Float.fromBits(0xbee3d70a.toInt())
    private val kWaterHi = Float.fromBits(0x3f39999a)
    private val kWaterLo = 0.25f
    private val kWaterShare = Float.fromBits(0x3f3ba5e3)
    private val kFatFreeCap = Float.fromBits(0x3f7851ec)
    private val kProtein = Float.fromBits(0x3e8ccccd)
    private val kProteinOffset = Float.fromBits(0xbfae147b.toInt())

    private fun decode(param: Long): Long {
        val value = param and 0xffffffffL
        val mixed = (value shr 8 and 0xf0L) or (value shr 4 and 0xfL)
        val packed = (value shr 8 and 0xf00L) or (value and 0xfL) or (value shr 12 and 0xf000L) or (value shr 4 and 0xf0L)
        val difference = (packed - mixed * (value shr 20 and 0xfL)) and 0xffffL
        return difference xor mixed
    }

    private fun segmentOk(ohm: Double, low: Double, high: Double) = ohm in low..high
}
