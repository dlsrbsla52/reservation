package com.media.bus.iam.audit

import tools.jackson.databind.json.JsonMapper

/** 감사 로그 detail(jsonb)에 넣을 JSON을 만든다. 줄바꿈이나 따옴표가 든 값을 문자열로 이어 붙이면 저장에 실패한다. */
fun auditDetail(vararg fields: Pair<String, Any?>): String = JsonMapper.shared().writeValueAsString(mapOf(*fields))
