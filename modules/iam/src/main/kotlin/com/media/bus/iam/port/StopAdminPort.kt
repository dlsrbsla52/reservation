package com.media.bus.iam.port

import com.media.bus.common.web.wrapper.PageResult
import com.media.bus.iam.port.dto.stop.*
import java.math.BigDecimal
import java.util.*

/** 관리자 기능이 쓰는 stop 모듈 포트 */
interface StopAdminPort {

    /** pk(UUID) 기준으로 정류소를 조회한다. 없으면 빈 리스트. */
    fun getStopByPk(pk: UUID): List<StopInfo>

    /** stopId(9자리 표준 정류소 ID) 기준으로 정류소를 조회한다. 형식이 다르면 400, 없으면 빈 리스트. */
    fun getStopByStopId(stopId: String): List<StopInfo>

    /** arsNo(5자리 정류장 번호) 기준으로 정류소를 모두 조회한다. 같은 번호를 쓰는 정류소가 여럿일 수 있다. 형식이 다르면 400. */
    fun getStopsByArsNo(arsNo: String): List<StopInfo>

    /** stopName(이름 전방 일치) 기준으로 최대 100건을 조회한다. 초과하면 400으로 페이지 검색을 안내한다. */
    fun getStopByStopName(stopName: String): List<StopInfo>

    /** pk(UUID) 복수 일괄 조회. 누락된 id는 결과에 포함되지 않는다. */
    fun getStopsByPks(pks: Collection<UUID>): List<StopInfo>

    /** 관리자 목록 화면용 정류소 페이지 조회. `keyword`·`stopsType`은 선택 필터. */
    fun getStopPage(
        page: Int,
        size: Int,
        keyword: String?,
        stopsType: String?,
    ): PageResult<StopInfo>

    /** 정류소 단가 조회. 등록된 단가가 없으면 `null`. */
    fun getStopPrice(stopId: UUID): StopPriceInfo?

    /** 정류소 단가 신규 등록. */
    fun createStopPrice(
        stopId: UUID,
        unitPrice: BigDecimal,
        registeredById: UUID,
    ): StopPriceInfo

    /** 정류소 단가 수정. */
    fun updateStopPrice(
        stopId: UUID,
        unitPrice: BigDecimal,
        changedById: UUID,
    ): StopPriceInfo

    /** 정류소 단가 삭제. */
    fun deleteStopPrice(stopId: UUID, changedById: UUID)

    /** 지도 영역 내 정류소 마커 조회. 응답이 비면 오류로 본다. */
    fun getStopsInBounds(
        swLat: String,
        swLng: String,
        neLat: String,
        neLng: String,
        limit: Int?,
        stopsType: String?,
    ): StopBoundsInfo

    /** 정류소 단건 수기 등록. */
    fun createSimpleStop(request: SimpleStopCreateRequest, registeredById: UUID)

    /** 공공 API 전체 정류소 일괄 등록. 이미 실행 중이면 409. */
    fun registerBulk(): StopBulkRegisterInfo

    /** 사용 중인 시도·시군구를 코드순으로 조회한다. level(SIDO | SIGUNGU)이 다르면 400, parentCode가 시도 2자리가 아니면 400. */
    fun getRegions(level: String?, parentCode: String?): List<RegionInfo>

    /** 코드들로 지역을 조회한다(사용 안 함 포함). 없거나 형식이 다른 코드는 빠진다. */
    fun getRegionsByCodes(codes: Collection<String>): List<RegionInfo>

    /** 부킹할 수 있는 정류장만 이름순으로 조회한다. */
    fun getBookableStopPage(
        keyword: String?,
        page: Int,
        size: Int,
    ): PageResult<BookableStopInfo>

    /** 관리 대상 정류장의 등급과 부킹 가능 여부. 관리 대상이 아니면 맵에 없다. */
    fun getManagedStopInfos(stopIds: Collection<UUID>): Map<UUID, ManagedStopInfo>

    /** 정류장 지역에서 상위로 올라간 코드 목록(아래 → 위). 지역이 없으면 맵에 없다. */
    fun getRegionChains(stopIds: Collection<UUID>): Map<UUID, List<String>>

    /** 정류장 지역 이름(관리 대상 정류장 목록의 regionName과 같은 글자). 지역이 없으면 맵에 없다. */
    fun getRegionNames(stopIds: Collection<UUID>): Map<UUID, String>
}
