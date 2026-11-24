# NCP 공식 상품 페이지 기준 시간당 요금(원, 부가세 별도). docs/design.md 8.4
# 3세대(g3) 서버 요금에는 부팅 디스크가 들어 있지 않다. 부팅 디스크는 SSD(CB) GB당 시간 0.16원으로 따로 과금된다.
locals {
  hourly_price_krw = {
    "s2-g3"     = 115
    "s4-g3"     = 237
    nat_gateway = 56
    public_ip   = 5.6
    ssd_per_gb  = 0.16
  }

  estimated_hourly_cost = (
    sum([for s in values(local.active_servers) : local.hourly_price_krw[s.spec[var.stage]]])
    + sum([for s in values(local.active_servers) : s.disk_gb]) * local.hourly_price_krw.ssd_per_gb
    + local.hourly_price_krw.nat_gateway
    + local.hourly_price_krw.public_ip
  )
}
