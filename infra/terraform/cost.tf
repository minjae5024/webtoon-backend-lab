# 2026-11-23 NCP 공식 상품 페이지 기준 시간당 요금(원, 부가세 별도). docs/design.md 8.4
locals {
  hourly_price_krw = {
    "s2-g3"     = 115
    "s4-g3"     = 237
    nat_gateway = 56
    public_ip   = 5.6
  }

  estimated_hourly_cost = (
    sum([for s in values(local.active_servers) : local.hourly_price_krw[s.spec[var.stage]]])
    + local.hourly_price_krw.nat_gateway
    + local.hourly_price_krw.public_ip
  )
}
