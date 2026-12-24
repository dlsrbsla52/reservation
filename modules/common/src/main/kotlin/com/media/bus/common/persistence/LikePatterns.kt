package com.media.bus.common.persistence

import org.jetbrains.exposed.v1.core.LikePattern

private const val ESCAPE = '\\'

private val ANY = LikePattern("%", ESCAPE)

/** [text]가 들어 있는 값을 찾는 LIKE 패턴. `%`·`_`·`\`는 글자 그대로 찾는다. 트랜잭션 안에서 부른다(DB 방언을 본다). */
fun containsPattern(text: String): LikePattern = ANY + LikePattern.ofLiteral(text, ESCAPE) + ANY

/** [text]로 시작하는 값을 찾는 LIKE 패턴. 특수 문자 처리는 [containsPattern]과 같다. */
fun startsWithPattern(text: String): LikePattern = LikePattern.ofLiteral(text, ESCAPE) + ANY
