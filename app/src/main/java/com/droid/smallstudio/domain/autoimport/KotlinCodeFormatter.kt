package com.droid.smallstudio.domain.autoimport

import com.droid.smallstudio.data.BuildDiagnostic
import com.droid.smallstudio.data.BuildSeverity

data class CodeFormatResult(
    val formattedCode: String,
    val fixesApplied: Int
)

/**
 * Fast, deterministic Kotlin / Jetpack Compose formatting checker and auto-formatter.
 * - Zero external dependencies, sub-millisecond execution on typical files.
 * - Respects string literals ("...", """..."""), char literals ('a'), and line/block comments.
 */
object KotlinCodeFormatter {

    private const val INDENT_SPACES = 4
    private const val MAX_DIAGNOSTICS_PER_FILE = 30

    fun isSupportedFile(filePath: String?): Boolean {
        if (filePath.isNullOrBlank()) return false
        return filePath.endsWith(".kt", ignoreCase = true) ||
            filePath.endsWith(".kts", ignoreCase = true)
    }

    fun checkFormatting(filePath: String, source: String): List<BuildDiagnostic> {
        if (!isSupportedFile(filePath) || source.isEmpty()) return emptyList()

        val diagnostics = mutableListOf<BuildDiagnostic>()
        val lines = source.replace("\r\n", "\n").replace("\r", "\n").split('\n')

        var braceDepth = 0
        var parenDepth = 0
        var inBlockComment = false
        var inTripleString = false
        var consecutiveBlanks = 0

        for (idx in lines.indices) {
            if (diagnostics.size >= MAX_DIAGNOSTICS_PER_FILE) break
            val lineNum = idx + 1
            val rawLine = lines[idx]

            // Trailing whitespace check (outside triple-quoted raw strings)
            if (!inTripleString && rawLine.isNotEmpty() && (rawLine.last() == ' ' || rawLine.last() == '\t')) {
                diagnostics.add(
                    BuildDiagnostic(
                        severity = BuildSeverity.WARNING,
                        file = filePath,
                        line = lineNum,
                        column = rawLine.length,
                        message = "Formatage : espace(s) superflu(s) en fin de ligne."
                    )
                )
            }

            val trimmed = rawLine.trim()
            if (trimmed.isEmpty()) {
                if (!inTripleString) {
                    consecutiveBlanks++
                    if (consecutiveBlanks >= 2 && idx < lines.lastIndex) {
                        diagnostics.add(
                            BuildDiagnostic(
                                severity = BuildSeverity.WARNING,
                                file = filePath,
                                line = lineNum,
                                column = 1,
                                message = "Formatage : ligne vide redondante (maximum 1 ligne vide consécutive)."
                            )
                        )
                    }
                }
                continue
            }
            consecutiveBlanks = 0

            val startedInSpecial = inBlockComment || inTripleString
            if (!startedInSpecial) {
                val leadingWs = rawLine.takeWhile { it == ' ' || it == '\t' }
                if (leadingWs.contains('\t')) {
                    diagnostics.add(
                        BuildDiagnostic(
                            severity = BuildSeverity.WARNING,
                            file = filePath,
                            line = lineNum,
                            column = leadingWs.indexOf('\t') + 1,
                            message = "Formatage : tabulation détectée (utiliser 4 espaces)."
                        )
                    )
                } else {
                    val closingBracesAtStart = trimmed.takeWhile { it == '}' }.length
                    val closingParensAtStart = trimmed.takeWhile { it == ')' }.length
                    val effectiveBraceDepth = (braceDepth - closingBracesAtStart).coerceAtLeast(0)
                    val effectiveParenDepth = (parenDepth - closingParensAtStart).coerceAtLeast(0)
                    val expectedMinIndent = effectiveBraceDepth * INDENT_SPACES
                    val isContinuation = trimmed.startsWith(".") ||
                        trimmed.startsWith("?.") ||
                        trimmed.startsWith("?:") ||
                        trimmed.startsWith("&&") ||
                        trimmed.startsWith("||") ||
                        trimmed.startsWith("+") ||
                        trimmed.startsWith("-") ||
                        trimmed.startsWith("->") ||
                        trimmed.startsWith("*") ||
                        effectiveParenDepth > 0

                    val actualSpaces = leadingWs.length
                    if (actualSpaces < expectedMinIndent) {
                        diagnostics.add(
                            BuildDiagnostic(
                                severity = BuildSeverity.WARNING,
                                file = filePath,
                                line = lineNum,
                                column = actualSpaces + 1,
                                message = "Formatage : indentation attendue d'au moins $expectedMinIndent espaces (actuel : $actualSpaces)."
                            )
                        )
                    } else if (!isContinuation && actualSpaces != expectedMinIndent && !trimmed.startsWith("//") && !trimmed.startsWith("/*")) {
                        diagnostics.add(
                            BuildDiagnostic(
                                severity = BuildSeverity.WARNING,
                                file = filePath,
                                line = lineNum,
                                column = actualSpaces + 1,
                                message = "Formatage : indentation attendue de $expectedMinIndent espaces (actuel : $actualSpaces)."
                            )
                        )
                    }
                }
            }

            // Scan code characters outside strings & comments for spacing rules and depth tracking
            val scan = scanLineCode(
                line = rawLine,
                inBlockComment = inBlockComment,
                inTripleString = inTripleString
            )
            inBlockComment = scan.outBlockComment
            inTripleString = scan.outTripleString

            if (diagnostics.size < MAX_DIAGNOSTICS_PER_FILE) {
                for (issue in scan.spacingIssues) {
                    if (diagnostics.size >= MAX_DIAGNOSTICS_PER_FILE) break
                    diagnostics.add(
                        BuildDiagnostic(
                            severity = BuildSeverity.WARNING,
                            file = filePath,
                            line = lineNum,
                            column = issue.column,
                            message = issue.message
                        )
                    )
                }
            }

            braceDepth = (braceDepth + scan.braceDelta).coerceAtLeast(0)
            parenDepth = (parenDepth + scan.parenDelta).coerceAtLeast(0)
        }

        return diagnostics
    }

    fun formatKotlinCode(source: String): CodeFormatResult {
        if (source.isEmpty()) return CodeFormatResult("", 0)

        val normalized = source.replace("\r\n", "\n").replace("\r", "\n")
        val lines = normalized.split('\n')
        val outLines = ArrayList<String>(lines.size)

        var braceDepth = 0
        var parenDepth = 0
        var inBlockComment = false
        var inTripleString = false
        var consecutiveBlanks = 0
        var fixes = 0

        for (idx in lines.indices) {
            val rawLine = lines[idx]
            val startedInTriple = inTripleString
            val startedInComment = inBlockComment

            if (startedInTriple) {
                outLines.add(rawLine)
                val scan = scanLineCode(rawLine, inBlockComment = false, inTripleString = true)
                inTripleString = scan.outTripleString
                continue
            }

            val rtrimmed = rawLine.trimEnd(' ', '\t')
            if (rtrimmed.length != rawLine.length) fixes++

            if (rtrimmed.trim().isEmpty()) {
                consecutiveBlanks++
                if (consecutiveBlanks >= 2) {
                    fixes++
                    continue
                }
                outLines.add("")
                continue
            }
            consecutiveBlanks = 0

            val trimmed = rtrimmed.trim()
            val formattedBody = if (startedInComment) {
                trimmed
            } else {
                formatCodeSpacingOutsideStrings(trimmed, inBlockComment = false).also {
                    if (it != trimmed) fixes++
                }
            }

            val closingBracesAtStart = if (startedInComment) 0 else formattedBody.takeWhile { it == '}' }.length
            val closingParensAtStart = if (startedInComment) 0 else formattedBody.takeWhile { it == ')' }.length
            val effectiveBraceDepth = (braceDepth - closingBracesAtStart).coerceAtLeast(0)
            val effectiveParenDepth = (parenDepth - closingParensAtStart).coerceAtLeast(0)

            val isDotContinuation = !startedInComment && (
                formattedBody.startsWith(".") ||
                    formattedBody.startsWith("?.") ||
                    formattedBody.startsWith("?:") ||
                    formattedBody.startsWith("&&") ||
                    formattedBody.startsWith("||")
                )
            val targetIndentSpaces = if (startedInComment && formattedBody.startsWith("*")) {
                effectiveBraceDepth * INDENT_SPACES + 1
            } else {
                val extraLevels = (if (effectiveParenDepth > 0) 1 else 0) + (if (isDotContinuation && effectiveParenDepth == 0) 1 else 0)
                (effectiveBraceDepth + extraLevels) * INDENT_SPACES
            }

            val indented = " ".repeat(targetIndentSpaces) + formattedBody
            if (indented != rawLine) fixes++
            outLines.add(indented)

            val scan = scanLineCode(
                line = formattedBody,
                inBlockComment = inBlockComment,
                inTripleString = inTripleString
            )
            inBlockComment = scan.outBlockComment
            inTripleString = scan.outTripleString
            braceDepth = (braceDepth + scan.braceDelta).coerceAtLeast(0)
            parenDepth = (parenDepth + scan.parenDelta).coerceAtLeast(0)
        }

        // Remove trailing extra blank lines while keeping a clean final result
        while (outLines.size > 1 && outLines.last().isEmpty() && outLines[outLines.size - 2].isEmpty()) {
            outLines.removeAt(outLines.lastIndex)
            fixes++
        }

        val result = outLines.joinToString("\n")
        return CodeFormatResult(
            formattedCode = result,
            fixesApplied = if (result == normalized) 0 else fixes.coerceAtLeast(1)
        )
    }

    private data class SpacingIssue(val column: Int, val message: String)

    private data class LineScanResult(
        val braceDelta: Int,
        val parenDelta: Int,
        val outBlockComment: Boolean,
        val outTripleString: Boolean,
        val spacingIssues: List<SpacingIssue>
    )

    private fun scanLineCode(
        line: String,
        inBlockComment: Boolean,
        inTripleString: Boolean
    ): LineScanResult {
        var blockComment = inBlockComment
        var tripleString = inTripleString
        var inString = false
        var inChar = false
        var braceDelta = 0
        var parenDelta = 0
        val issues = mutableListOf<SpacingIssue>()

        var i = 0
        val n = line.length
        while (i < n) {
            val ch = line[i]
            val next = if (i + 1 < n) line[i + 1] else '\u0000'
            val next2 = if (i + 2 < n) line[i + 2] else '\u0000'

            if (blockComment) {
                if (ch == '*' && next == '/') {
                    blockComment = false
                    i += 2
                } else {
                    i++
                }
                continue
            }

            if (tripleString) {
                if (ch == '"' && next == '"' && next2 == '"') {
                    tripleString = false
                    i += 3
                } else {
                    i++
                }
                continue
            }

            if (inString) {
                if (ch == '\\' && i + 1 < n) {
                    i += 2
                } else if (ch == '"') {
                    inString = false
                    i++
                } else {
                    i++
                }
                continue
            }

            if (inChar) {
                if (ch == '\\' && i + 1 < n) {
                    i += 2
                } else if (ch == '\'') {
                    inChar = false
                    i++
                } else {
                    i++
                }
                continue
            }

            // Start of comment or string
            if (ch == '/' && next == '/') {
                break // rest of line is comment
            }
            if (ch == '/' && next == '*') {
                blockComment = true
                i += 2
                continue
            }
            if (ch == '"' && next == '"' && next2 == '"') {
                tripleString = true
                i += 3
                continue
            }
            if (ch == '"') {
                inString = true
                i++
                continue
            }
            if (ch == '\'') {
                inChar = true
                i++
                continue
            }

            // Code character checks
            when (ch) {
                '{' -> {
                    braceDelta++
                    if (i > 0) {
                        val prev = line[i - 1]
                        if (prev == ')' || prev.isLetterOrDigit() || prev == '>') {
                            issues.add(SpacingIssue(i + 1, "Formatage : espace manquant avant '{'."))
                        }
                    }
                }
                '}' -> braceDelta--
                '(' -> parenDelta++
                ')' -> parenDelta--
                '.' -> {
                    if (i > 0 && (line[i - 1].isLetterOrDigit() || line[i - 1] == ')' || line[i - 1] == ']') && next == ' ') {
                        var k = i + 1
                        while (k < n && line[k] == ' ') k++
                        if (k < n && (line[k].isLetter() || line[k] == '_')) {
                            issues.add(SpacingIssue(i + 2, "Formatage : espace superflu après '.'."))
                        }
                    }
                }
                ',' -> {
                    if (next != '\u0000' && next != ' ' && next != ')' && next != ']' && next != '"') {
                        issues.add(SpacingIssue(i + 2, "Formatage : espace manquant après ','."))
                    }
                }
            }
            i++
        }

        return LineScanResult(
            braceDelta = braceDelta,
            parenDelta = parenDelta,
            outBlockComment = blockComment,
            outTripleString = tripleString,
            spacingIssues = issues
        )
    }

    private fun formatCodeSpacingOutsideStrings(line: String, inBlockComment: Boolean): String {
        val sb = StringBuilder(line.length + 8)
        var blockComment = inBlockComment
        var inString = false
        var inChar = false
        var i = 0
        val n = line.length

        while (i < n) {
            val ch = line[i]
            val next = if (i + 1 < n) line[i + 1] else '\u0000'
            val next2 = if (i + 2 < n) line[i + 2] else '\u0000'

            if (blockComment) {
                sb.append(ch)
                if (ch == '*' && next == '/') {
                    sb.append(next)
                    blockComment = false
                    i += 2
                } else {
                    i++
                }
                continue
            }

            if (inString) {
                sb.append(ch)
                if (ch == '\\' && i + 1 < n) {
                    sb.append(next)
                    i += 2
                } else {
                    if (ch == '"') inString = false
                    i++
                }
                continue
            }

            if (inChar) {
                sb.append(ch)
                if (ch == '\\' && i + 1 < n) {
                    sb.append(next)
                    i += 2
                } else {
                    if (ch == '\'') inChar = false
                    i++
                }
                continue
            }

            if (ch == '/' && next == '/') {
                sb.append(line.substring(i))
                break
            }
            if (ch == '/' && next == '*') {
                sb.append("/*")
                blockComment = true
                i += 2
                continue
            }
            if (ch == '"' && next == '"' && next2 == '"') {
                sb.append(line.substring(i))
                break
            }
            if (ch == '"') {
                inString = true
                sb.append(ch)
                i++
                continue
            }
            if (ch == '\'') {
                inChar = true
                sb.append(ch)
                i++
                continue
            }

            when (ch) {
                '{' -> {
                    if (sb.isNotEmpty()) {
                        val prev = sb.last()
                        if (prev == ')' || prev.isLetterOrDigit() || prev == '>') {
                            sb.append(' ')
                        }
                    }
                    sb.append('{')
                    i++
                }
                '.' -> {
                    sb.append('.')
                    if (sb.length >= 2 && (sb[sb.length - 2].isLetterOrDigit() || sb[sb.length - 2] == ')' || sb[sb.length - 2] == ']') && next == ' ') {
                        var k = i + 1
                        while (k < n && line[k] == ' ') k++
                        if (k < n && (line[k].isLetter() || line[k] == '_')) {
                            i = k
                            continue
                        }
                    }
                    i++
                }
                ',' -> {
                    sb.append(',')
                    if (next != '\u0000' && next != ' ' && next != ')' && next != ']') {
                        sb.append(' ')
                    }
                    i++
                }
                else -> {
                    sb.append(ch)
                    i++
                }
            }
        }
        return sb.toString()
    }
}
