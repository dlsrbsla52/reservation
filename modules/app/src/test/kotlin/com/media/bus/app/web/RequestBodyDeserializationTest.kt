package com.media.bus.app.web

import com.media.bus.iam.admin.dto.CreateAdminContractRequest
import com.media.bus.iam.admin.dto.CreateContractPricingPolicyRequest
import com.media.bus.iam.port.dto.content.*
import com.media.bus.iam.sales.dto.CreateCommissionPolicyVersionsRequest
import com.media.bus.iam.sales.dto.CreateCommissionRateTableRequest
import com.media.bus.iam.sales.dto.CreateSellerTypePeriodRequest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping
import tools.jackson.databind.json.JsonMapper
import java.time.LocalDate
import kotlin.reflect.KClass
import kotlin.reflect.full.primaryConstructor

/** Spring이 실제로 쓰는 JSON 매퍼로 요청 DTO의 생략 가능한 필드를 읽는다 */
@BusAppContextTest
class RequestBodyDeserializationTest {

    @Autowired
    private lateinit var mapper: JsonMapper

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    private lateinit var handlerMapping: RequestMappingHandlerMapping

    @Test
    fun `관리자 콘텐츠 요청은 생략 가능한 Boolean과 List를 빼도 읽힌다`() {
        val notice = mapper.readValue("""{"title":"t","body":"b"}""", AdminNoticeRequest::class.java)
        val portfolio = mapper.readValue(
            """{"title":"t","category":"ETC","imageKey":"portfolio/a.webp","thumbnailKey":"portfolio/a_thumb.webp"}""",
            AdminPortfolioRequest::class.java,
        )
        val faq = mapper.readValue("""{"category":"MEDIA","question":"q","answer":"a"}""", AdminFaqRequest::class.java)
        val upload = mapper.readValue(
            """{"purpose":"NOTICE","contentType":"image/webp","contentLength":10}""",
            AdminImageUploadRequest::class.java,
        )
        val status = mapper.readValue("""{"status":"DONE"}""", AdminInquiryStatusRequest::class.java)

        assertThat(notice.imageKeys).isNull()
        assertThat(notice.pinned).isNull()
        assertThat(portfolio.visible).isNull()
        assertThat(faq.visible).isNull()
        assertThat(upload.thumbnail).isNull()
        assertThat(status.memo).isNull()
    }

    @Test
    fun `개월 계약 요청은 종료일과 금액과 담당자를 생략할 수 있다`() {
        val request = mapper.readValue(
            """
            {
              "stopId": "018f1e2a-0000-7000-8000-000000000001",
              "contractName": "정류소 광고 계약",
              "paymentCycle": "MONTHLY",
              "paymentMethod": "CARD",
              "contractStartDate": "2027-01-31T00:00:00+09:00",
              "durationMonths": 1
            }
            """.trimIndent(),
            CreateAdminContractRequest::class.java,
        )

        assertThat(request.durationMonths).isEqualTo(1)
        assertThat(request.contractEndDate).isNull()
        assertThat(request.managerId).isNull()
        assertThat(request.totalAmount).isNull()
    }

    @Test
    fun `판매 조건 요청은 날짜와 금액과 할인 구간을 읽는다`() {
        val request = mapper.readValue(
            """
            {
              "effectiveFrom": "2027-01-01",
              "shortTermSurchargeMonthly": 12345,
              "shortTermMaxMonths": 5,
              "benefitMinMonths": 12,
              "benefitMaxMonths": 12,
              "freeDesignChangesPerYear": 3,
              "terminationNoticeDays": 17,
              "billingMonthsAfterTermination": 2,
              "plans": [{"paymentPlan": "MONTHLY", "bonusMonths": 3, "discountTiers": [{"minPaidStops": 3, "discountRate": 3.25}]}]
            }
            """.trimIndent(),
            CreateContractPricingPolicyRequest::class.java,
        )

        assertThat(request.effectiveFrom).isEqualTo(LocalDate.parse("2027-01-01"))
        assertThat(request.shortTermSurchargeMonthly).isEqualByComparingTo("12345")
        assertThat(request.plans.single().discountTiers.single().discountRate).isEqualByComparingTo("3.25")
        assertThat(request.toPortRequest().plans.single().discountTiers.single().minPaidStops).isEqualTo(3)
    }

    @Test
    fun `판매자 유형과 인센티브형 요율표 요청은 생략 가능한 칸을 빼도 읽힌다`() {
        val sellerType = mapper.readValue(
            """{"sellerType":"INCENTIVE","effectiveFrom":"2031-01-10"}""",
            CreateSellerTypePeriodRequest::class.java,
        )
        val rateTable = mapper.readValue(
            """{"sellerType":"INCENTIVE","effectiveFrom":"2031-01-10","baseRate":1.11,"premiumRate":2.22}""",
            CreateCommissionRateTableRequest::class.java,
        )

        assertThat(sellerType.effectiveTo).isNull()
        assertThat(sellerType.reason).isNull()
        assertThat(rateTable.lowTierCount).isNull()
        assertThat(rateTable.lowTierRate).isNull()
        assertThat(rateTable.premiumCountsTowardTier).isNull()
        assertThat(rateTable.reason).isNull()
    }

    @Test
    fun `요율 묶음 요청은 보내지 않은 판과 생략 가능한 칸을 null로 읽고 빈 할증 자치구 목록은 빈 목록으로 읽는다`() {
        val districtsOnly = mapper.readValue(
            """{"effectiveFrom":"2031-01-10","premiumDistricts":[]}""",
            CreateCommissionPolicyVersionsRequest::class.java,
        )
        val incentiveOnly = mapper.readValue(
            """{"effectiveFrom":"2031-01-10","incentive":{"baseRate":1.11,"premiumRate":2.22}}""",
            CreateCommissionPolicyVersionsRequest::class.java,
        )

        assertThat(listOf(districtsOnly.incentive, districtsOnly.salaried, districtsOnly.reason)).containsOnlyNulls()
        assertThat(districtsOnly.premiumDistricts).isEmpty()
        assertThat(incentiveOnly.premiumDistricts).isNull()
        assertThat(incentiveOnly.incentive?.baseRate).isEqualByComparingTo("1.11")
        assertThat(
            listOf(
                incentiveOnly.incentive?.lowTierCount,
                incentiveOnly.incentive?.lowTierRate,
                incentiveOnly.incentive?.premiumCountsTowardTier,
            ),
        )
            .containsOnlyNulls()
    }

    @Test
    fun `모든 요청 본문 DTO에 null이 아닌 기본값 필드가 없다`() {
        val bodyTypes = handlerMapping.handlerMethods.values
            .flatMap { it.methodParameters.toList() }
            .filter { it.hasParameterAnnotation(RequestBody::class.java) }
            .map { it.parameterType.kotlin }
            .toSet()

        val offenders = bodyTypes.flatMap { nonNullDefaults(it, mutableSetOf()) }

        assertThat(bodyTypes).isNotEmpty
        assertThat(offenders).describedAs("Jackson이 Kotlin 기본값을 쓰지 않으므로 nullable로 바꿔야 하는 필드").isEmpty()
    }

    private fun nonNullDefaults(type: KClass<*>, visited: MutableSet<KClass<*>>): List<String> {
        if (!visited.add(type) || type.qualifiedName?.startsWith("com.media.bus") != true) return emptyList()
        val parameters = type.primaryConstructor?.parameters ?: return emptyList()
        val own = parameters.filter { it.isOptional && !it.type.isMarkedNullable }.map { "${type.simpleName}.${it.name}" }
        val nested = parameters.flatMap { parameter ->
            val classifiers = listOf(parameter.type) + parameter.type.arguments.mapNotNull { it.type }
            classifiers.mapNotNull { it.classifier as? KClass<*> }.flatMap { nonNullDefaults(it, visited) }
        }

        return own + nested
    }
}
