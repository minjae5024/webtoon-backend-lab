# NCP 공식 상품 페이지 기준 시간당 요금(원, 부가세 별도). docs/design.md 8.4
# 3세대(g3) 서버 요금에는 부팅 디스크가 들어 있지 않다. 부팅 디스크는 SSD(CB) GB당 시간 0.16원으로 따로 과금된다.
locals {
  hourly_price_krw = {
    "s2-g3" = 115
    "s4-g3" = 237
    # 본 가동 1일차에 요금 페이지(SSD Server, 한국)에서 확인했다. 처음에는 s4-g3의 2배(474원)로 어림했다
    "s8-g3" = 481
    # 실험 G1의 Kafka 브로커(High CPU). 11/28 요금 페이지(SSD Server, VPC 3세대 KVM, 한국)의 High CPU-g3 표에서 확인했다
    "c2-g3"     = 92
    nat_gateway = 56
    public_ip   = 5.6
    ssd_per_gb  = 0.16
  }

  estimated_hourly_cost = (
    sum([for name, spec in local.server_specs : local.hourly_price_krw[spec]])
    + sum(values(local.server_disks)) * local.hourly_price_krw.ssd_per_gb
    + local.hourly_price_krw.nat_gateway
    + local.hourly_price_krw.public_ip
  )
}
