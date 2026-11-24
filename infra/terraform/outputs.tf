output "edge_public_ip" {
  value = ncloud_public_ip.edge.public_ip
}

output "private_ips" {
  value = { for name, s in local.active_servers : name => s.ip }
}

output "ssh_config" {
  description = "~/.ssh/config에 붙여 넣으면 ssh db-1 처럼 바로 접속할 수 있다"
  value = join("\n", concat(
    [
      "Host edge-1",
      "  HostName ${ncloud_public_ip.edge.public_ip}",
      "  User root",
      "",
    ],
    flatten([
      for name, s in local.active_servers : [
        "Host ${name}",
        "  HostName ${s.ip}",
        "  User root",
        "  ProxyJump edge-1",
        "",
      ] if name != "edge-1"
    ])
  ))
}

output "estimated_hourly_cost_krw" {
  description = "서버, 부팅 디스크, NAT Gateway, 공인 IP의 시간당 요금 합계. 부가세는 빠져 있다"
  value       = local.estimated_hourly_cost
}
