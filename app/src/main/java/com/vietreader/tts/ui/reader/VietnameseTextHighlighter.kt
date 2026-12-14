package com.vietreader.tts.ui.reader

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import com.vietreader.tts.domain.model.HighlightLevel
import com.vietreader.tts.domain.text.TextSentenceSpan
import com.vietreader.tts.domain.text.TextWordSpan
import com.vietreader.tts.domain.text.VietnameseTextSegmenter

/**
 * Renders synchronized Compose [AnnotatedString] highlights across Paragraph, Sentence, and Word levels,
 * delegating pure text segmentation to [VietnameseTextSegmenter].
 */
object VietnameseTextHighlighter {

    fun getSentenceSpans(text: String): List<TextSentenceSpan> =
        VietnameseTextSegmenter.getSentenceSpans(text)

    fun getDrivingPhraseSpans(
        text: String,
        maxWordsPerPhrase: Int = 18
    ): List<TextSentenceSpan> =
        VietnameseTextSegmenter.getDrivingPhraseSpans(text, maxWordsPerPhrase)

    fun getWordSpans(text: String): List<TextWordSpan> =
        VietnameseTextSegmenter.getWordSpans(text)

    /**
     * Builds an [AnnotatedString] styled appropriately for the current [HighlightLevel].
     */
    fun buildHighlightedParagraph(
        text: String,
        isActive: Boolean,
        highlightLevel: HighlightLevel,
        activeWordStart: Int,
        activeWordEnd: Int,
        inkColor: Color,
        highlightBgColor: Color,
        highlightWordBgColor: Color,
        primaryColor: Color,
        sentenceSpans: List<TextSentenceSpan>? = null
    ): AnnotatedString {
        if (!isActive) {
            return AnnotatedString(text)
        }

        when (highlightLevel) {
            HighlightLevel.PARAGRAPH -> {
                return buildAnnotatedString {
                    withStyle(
                        SpanStyle(
                            color = inkColor,
                            fontWeight = FontWeight.Normal
                        )
                    ) {
                        append(text)
                    }
                }
            }

            HighlightLevel.SENTENCE -> {
                val sentences = sentenceSpans ?: getSentenceSpans(text)
                if (sentences.isEmpty()) return AnnotatedString(text)

                val activeSentence = if (activeWordStart >= 0) {
                    sentences.find { activeWordStart in it.start..it.end }
                        ?: sentences.firstOrNull { it.end > activeWordStart }
                        ?: sentences.last()
                } else {
                    sentences.first()
                }

                return buildAnnotatedString {
                    var lastIndex = 0
                    for (sentence in sentences) {
                        if (sentence.start > lastIndex) {
                            append(text.substring(lastIndex, sentence.start))
                        }

                        if (sentence == activeSentence) {
                            withStyle(
                                SpanStyle(
                                    background = highlightWordBgColor,
                                    color = inkColor,
                                    fontWeight = FontWeight.Normal
                                )
                            ) {
                                append(text.substring(sentence.start, sentence.end))
                            }
                        } else {
                            withStyle(
                                SpanStyle(
                                    color = inkColor.copy(alpha = 0.65f),
                                    fontWeight = FontWeight.Normal
                                )
                            ) {
                                append(text.substring(sentence.start, sentence.end))
                            }
                        }
                        lastIndex = sentence.end
                    }
                    if (lastIndex < text.length) {
                        append(text.substring(lastIndex))
                    }
                }
            }

            HighlightLevel.WORD -> {
                val sentences = sentenceSpans ?: getSentenceSpans(text)
                val activeSentence = if (activeWordStart >= 0) {
                    sentences.find { activeWordStart in it.start..it.end }
                        ?: sentences.firstOrNull { it.end > activeWordStart }
                        ?: sentences.lastOrNull()
                } else {
                    sentences.firstOrNull()
                }

                val validWordRange = if (activeWordStart >= 0 && activeWordEnd > activeWordStart && activeWordEnd <= text.length) {
                    activeWordStart until activeWordEnd
                } else if (activeSentence != null) {
                    val words = getWordSpans(activeSentence.text)
                    if (words.isNotEmpty()) {
                        (activeSentence.start + words[0].start) until (activeSentence.start + words[0].end)
                    } else null
                } else null

                return buildAnnotatedString {
                    var lastIndex = 0
                    for (sentence in sentences) {
                        if (sentence.start > lastIndex) {
                            append(text.substring(lastIndex, sentence.start))
                        }

                        val isCurSentence = sentence == activeSentence
                        if (isCurSentence && validWordRange != null) {
                            val wStart = validWordRange.first.coerceIn(sentence.start, sentence.end)
                            val wEnd = (validWordRange.last + 1).coerceIn(wStart, sentence.end)

                            if (wStart > sentence.start) {
                                withStyle(
                                    SpanStyle(
                                        background = highlightBgColor.copy(alpha = 0.35f),
                                        color = inkColor,
                                        fontWeight = FontWeight.Normal
                                    )
                                ) {
                                    append(text.substring(sentence.start, wStart))
                                }
                            }

                            if (wEnd > wStart) {
                                withStyle(
                                    SpanStyle(
                                        background = highlightWordBgColor,
                                        color = primaryColor,
                                        fontWeight = FontWeight.Bold
                                    )
                                ) {
                                    append(text.substring(wStart, wEnd))
                                }
                            }

                            if (wEnd < sentence.end) {
                                withStyle(
                                    SpanStyle(
                                        background = highlightBgColor.copy(alpha = 0.35f),
                                        color = inkColor,
                                        fontWeight = FontWeight.Normal
                                    )
                                ) {
                                    append(text.substring(wEnd, sentence.end))
                                }
                            }
                        } else {
                            withStyle(
                                SpanStyle(
                                    color = inkColor.copy(alpha = if (isCurSentence) 0.85f else 0.55f),
                                    fontWeight = FontWeight.Normal
                                )
                            ) {
                                append(text.substring(sentence.start, sentence.end))
                            }
                        }
                        lastIndex = sentence.end
                    }
                    if (lastIndex < text.length) {
                        append(text.substring(lastIndex))
                    }
                }
            }
        }
    }
}
