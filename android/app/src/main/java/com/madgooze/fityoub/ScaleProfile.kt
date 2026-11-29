package com.madgooze.fityoub

internal data class ScaleProfile(
    val age: Int?,
    val heightCm: Int?,
    val male: Boolean?,
    val caucasian: Boolean?,
) {
    fun newSession() = ScaleSession(male ?: false, heightCm ?: 170, age ?: 30)

    fun estimate(session: ScaleSession): BodyComposition.Reading? {
        return BodyComposition.read(
            session.lockedKg ?: return null,
            age ?: return null,
            heightCm ?: return null,
            male ?: return null,
            caucasian ?: return null,
            session.impedance,
        )
    }
}
