package com.media.bus.lint.ktlint

import com.pinterest.ktlint.cli.ruleset.core.api.RuleSetProviderV3
import com.pinterest.ktlint.rule.engine.core.api.RuleProvider
import com.pinterest.ktlint.rule.engine.core.api.RuleSetId

/** bus 규칙 묶음. 규칙별 적용 범위는 루트 `.editorconfig`의 `ktlint_bus_*` 값으로 정한다. */
class BusRuleSetProvider : RuleSetProviderV3(RuleSetId("bus")) {
    override fun getRuleProviders(): Set<RuleProvider> = setOf(
        RuleProvider { CommentPolicyRule() },
        RuleProvider { TestMethodNameRule() },
        RuleProvider { NoMethodDisplayNameRule() },
        RuleProvider { EntityFactoryNameRule() },
        RuleProvider { NoHardcodedExceptionMessageRule() },
        RuleProvider { NoRequiresNewRule() },
        RuleProvider { TransactionalProxyRule() },
        RuleProvider { NoFieldInjectionRule() },
        RuleProvider { ValidationUseSiteRule() },
        RuleProvider { RequestBodyValidRule() },
        RuleProvider { ControllerContractRule() },
        RuleProvider { AdapterContractRule() },
        RuleProvider { NoJvmInteropRule() },
        RuleProvider { NoSynchronizedRule() },
        RuleProvider { NoNotNullAssertionRule() },
        RuleProvider { NoSwallowedBroadCatchRule() },
        RuleProvider { NoRunCatchingRule() },
        RuleProvider { BaseEnumRule() },
        RuleProvider { TableSchemaRule() },
        RuleProvider { NoRelaxedMockRule() },
        RuleProvider { TestHasAssertionRule() },
        RuleProvider { BlankLineBeforeReturnRule() },
        RuleProvider { BlankLineAroundControlBlockRule() },
        RuleProvider { ClassBodyFirstBlankLineRule() },
        RuleProvider { SignatureWrappingRule() },
    )
}
