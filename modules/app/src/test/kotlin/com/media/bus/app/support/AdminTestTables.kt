package com.media.bus.app.support

import com.media.bus.content.entity.InquiryTable
import com.media.bus.iam.admin.entity.CommissionRateHistoryTable
import com.media.bus.iam.admin.entity.ManagerCommissionTable
import com.media.bus.iam.audit.entity.AuditLogTable
import com.media.bus.iam.auth.entity.MemberRoleTable
import com.media.bus.iam.auth.entity.PermissionTable
import com.media.bus.iam.auth.entity.RolePermissionTable
import com.media.bus.iam.auth.entity.RoleTable
import com.media.bus.iam.member.entity.MemberTable
import com.media.bus.iam.partner.entity.SalesAgencyMemberTable
import com.media.bus.iam.sales.entity.CommissionPremiumDistrictTable
import com.media.bus.iam.sales.entity.CommissionPremiumDistrictVersionTable
import com.media.bus.iam.sales.entity.CommissionRateTableTable
import com.media.bus.iam.sales.entity.SalesAgencyRateTable
import com.media.bus.iam.sales.entity.SalesAgencyTable
import com.media.bus.iam.sales.entity.SellerTypePeriodTable
import com.media.bus.iam.sales.zone.entity.SalesZoneDistrictTable
import com.media.bus.iam.sales.zone.entity.SalesZoneTable
import com.media.bus.reservation.booking.entity.BookingConfirmGroupTable
import com.media.bus.reservation.booking.entity.BookingConfirmItemTable
import com.media.bus.reservation.booking.entity.BookingLockTable
import com.media.bus.reservation.booking.entity.PartnerBookingSettingTable
import com.media.bus.reservation.booking.entity.ReservationHistoryTable
import com.media.bus.reservation.contract.entity.ContractDetailTable
import com.media.bus.reservation.contract.entity.ContractPricingDiscountTierTable
import com.media.bus.reservation.contract.entity.ContractPricingPlanRuleTable
import com.media.bus.reservation.contract.entity.ContractPricingPolicyTable
import com.media.bus.reservation.contract.entity.ContractTable
import com.media.bus.reservation.contracttarget.entity.ContractTargetTable
import com.media.bus.reservation.reservation.entity.ReservationConsultationTable
import com.media.bus.reservation.reservation.entity.ReservationTable
import com.media.bus.stop.entity.StopPriceTable
import com.media.bus.stop.entity.StopTable
import com.media.bus.stop.grade.entity.GradePriceTable
import com.media.bus.stop.grade.entity.GradeTableTable
import com.media.bus.stop.grade.entity.ManagedStopTable
import com.media.bus.stop.grade.entity.StopGradeTable
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager

/** 관리자 API 테스트가 쓰는 스키마와 테이블을 만든다. 트랜잭션 안에서 부른다 */
fun createAdminTestTables() {
    listOf("auth", "audit", "reservation", "stop", "content")
        .forEach { TransactionManager.current().exec("CREATE SCHEMA IF NOT EXISTS $it") }
    SchemaUtils.create(
        MemberTable,
        RoleTable,
        PermissionTable,
        MemberRoleTable,
        RolePermissionTable,
        ManagerCommissionTable,
        CommissionRateHistoryTable,
        AuditLogTable,
        ReservationTable,
        ReservationConsultationTable,
        ContractTable,
        ContractDetailTable,
        StopTable,
        StopPriceTable,
        InquiryTable,
        ContractPricingPolicyTable,
        ContractPricingPlanRuleTable,
        ContractPricingDiscountTierTable,
        SalesAgencyTable,
        SellerTypePeriodTable,
        CommissionRateTableTable,
        CommissionPremiumDistrictVersionTable,
        CommissionPremiumDistrictTable,
        SalesAgencyRateTable,
        SalesAgencyMemberTable,
        SalesZoneTable,
        SalesZoneDistrictTable,
        ManagedStopTable,
        GradeTableTable,
        StopGradeTable,
        GradePriceTable,
        BookingLockTable,
        ReservationHistoryTable,
        ContractTargetTable,
        BookingConfirmGroupTable,
        BookingConfirmItemTable,
        PartnerBookingSettingTable,
    )
}
