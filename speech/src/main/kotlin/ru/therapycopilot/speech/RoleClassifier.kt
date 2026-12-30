package ru.therapycopilot.speech

enum class HeardRole(val titleRu: String) {
    SPECIALIST("специалист"),
    INTERLOCUTOR("собеседник"),
    UNCLEAR("неясно"),
}

data class RoleThresholds(
    val specialistMin: Float = 0.55f,
    val interlocutorMax: Float = 0.35f,
    val minSeconds: Float = 1.0f,
)

object RoleClassifier {
    fun classify(
        similarity: Float?,
        durationSeconds: Float,
        overlap: Boolean,
        thresholds: RoleThresholds = RoleThresholds(),
    ): HeardRole {
        if (overlap || durationSeconds < thresholds.minSeconds || similarity == null) {
            return HeardRole.UNCLEAR
        }
        return when {
            similarity >= thresholds.specialistMin -> HeardRole.SPECIALIST
            similarity <= thresholds.interlocutorMax -> HeardRole.INTERLOCUTOR
            else -> HeardRole.UNCLEAR
        }
    }

    /** Session transcript uses only two roles. The nearer side of the gap wins. */
    fun twoRoles(similarity: Float?, thresholds: RoleThresholds = RoleThresholds()): HeardRole {
        if (similarity == null) return HeardRole.INTERLOCUTOR
        val edge = (thresholds.specialistMin + thresholds.interlocutorMax) / 2f
        return if (similarity >= edge) HeardRole.SPECIALIST else HeardRole.INTERLOCUTOR
    }

    fun cosine(left: FloatArray, right: FloatArray): Float {
        if (left.isEmpty() || left.size != right.size) return 0f
        var dot = 0.0
        var leftNorm = 0.0
        var rightNorm = 0.0
        for (i in left.indices) {
            dot += left[i] * right[i]
            leftNorm += left[i] * left[i]
            rightNorm += right[i] * right[i]
        }
        val denom = kotlin.math.sqrt(leftNorm) * kotlin.math.sqrt(rightNorm)
        if (denom == 0.0) return 0f
        return (dot / denom).toFloat()
    }

    fun suggest(specialist: List<Float>, interlocutor: List<Float>): RoleThresholds? {
        if (specialist.size < 2 || interlocutor.size < 2) return null
        val specialistFloor = specialist.min()
        val interlocutorCeiling = interlocutor.max()
        if (specialistFloor < interlocutorCeiling + 0.08f) return null
        val middle = (specialistFloor + interlocutorCeiling) / 2f
        val specialistMin = (middle + 0.02f).coerceIn(0.40f, 0.85f)
        val interlocutorMax = (middle - 0.02f).coerceIn(0.10f, specialistMin - 0.05f)
        return RoleThresholds(specialistMin = specialistMin, interlocutorMax = interlocutorMax)
    }

    fun average(embeddings: List<FloatArray>): FloatArray? {
        if (embeddings.isEmpty()) return null
        val dim = embeddings.first().size
        if (embeddings.any { it.size != dim }) return null
        val sum = FloatArray(dim)
        for (embedding in embeddings) {
            for (i in 0 until dim) sum[i] += embedding[i]
        }
        var norm = 0.0
        for (value in sum) norm += value * value
        val scale = kotlin.math.sqrt(norm).toFloat()
        if (scale == 0f) return null
        for (i in sum.indices) sum[i] /= scale
        return sum
    }
}
