package com.example.momoguard

object MessageRiskResolver {

    fun analyze(analyzer: MomoGuardAnalyzer, text: String): FraudAnalysis {
        return runCatching { analyzer.analyze(text) }.getOrElse {
            fallbackAnalysis(text)
        }
    }

    fun fallbackAnalysis(text: String): FraudAnalysis {
        return RiskSignalScorer.fallbackAnalysis(text)
    }
}
