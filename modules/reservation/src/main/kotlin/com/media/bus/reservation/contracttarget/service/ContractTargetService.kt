package com.media.bus.reservation.contracttarget.service

import com.media.bus.reservation.contracttarget.repository.ContractTargetRepository

/** 계약 대상의 트랜잭션 경계. 함수는 구현하는 쪽이 정하고 테스트는 ContractTargetFacade로만 한다 */
class ContractTargetService(
    private val contractTargetRepository: ContractTargetRepository,
)
