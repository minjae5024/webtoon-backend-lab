# 실제 NCP를 호출하지 않는 가짜 프로바이더로 단계별 구성과 규칙을 확인한다.
# 이미지 번호는 변수로 넘긴다. Terraform의 가짜 프로바이더는 ncloud_server_image_numbers의
# 중첩 리스트 속성 값을 만들어 내지 못해 데이터 소스 경로는 여기서 검증하지 않는다.
mock_provider "ncloud" {}

variables {
  admin_cidrs         = ["203.0.113.10/32"]
  ssh_public_key_path = "./tests/fixtures/test_key.pub"
  server_image_number = "100000"
}

run "rehearsal_creates_five_small_servers" {
  command = apply

  variables {
    stage = "rehearsal"
  }

  assert {
    condition     = toset(keys(ncloud_server.server)) == toset(["edge-1", "app-1", "db-1", "db-2", "mid-1"])
    error_message = "예행에는 상시 서버 5대만 있어야 한다"
  }

  assert {
    condition     = alltrue([for s in ncloud_server.server : s.server_spec_code == "s2-g3"])
    error_message = "예행 서버는 전부 s2-g3여야 한다"
  }

  # 가짜 프로바이더는 API의 내용 검사를 하지 않는다. 2026-11-24 예행에서 한글 주석 때문에 생성이 실패했다.
  assert {
    condition     = can(regex("^[[:ascii:]]*$", ncloud_init_script.bootstrap.content))
    error_message = "NCP Init Script는 영어(ASCII)만 받는다(returnCode 908). templates/의 스크립트에 한글을 쓰지 않는다"
  }

  assert {
    condition     = output.estimated_hourly_cost_krw == 115 * 5 + (30 + 20 + 50 + 50 + 50) * 0.16 + 56 + 5.6
    error_message = "예행의 시간당 요금 계산이 틀렸다"
  }
}

run "main_upsizes_database_and_middleware" {
  command = apply

  variables {
    stage = "main"
  }

  assert {
    condition = {
      for name, s in ncloud_server.server : name => s.server_spec_code
      } == {
      edge-1 = "s2-g3", app-1 = "s2-g3", db-1 = "s4-g3", db-2 = "s4-g3", mid-1 = "s4-g3"
    }
    error_message = "본 가동 사양이 설계(8.1)와 다르다"
  }

  assert {
    condition     = ncloud_server.server["db-1"].server_spec_code == ncloud_server.server["db-2"].server_spec_code
    error_message = "MySQL 원본과 복제본은 같은 사양이어야 한다"
  }

  assert {
    condition     = output.estimated_hourly_cost_krw == 237 * 3 + 115 * 2 + (30 + 20 + 50 + 50 + 50) * 0.16 + 56 + 5.6
    error_message = "본 가동의 시간당 요금 계산이 틀렸다"
  }
}

run "load_test_adds_app_and_load_generator" {
  command = apply

  variables {
    stage     = "main"
    load_test = true
  }

  assert {
    condition     = length(ncloud_server.server) == 8
    error_message = "부하 테스트 때는 app-2, app-3, load-1이 더해져 8대여야 한다"
  }

  assert {
    condition     = output.estimated_hourly_cost_krw == 237 * 4 + 115 * 4 + (30 + 20 * 3 + 50 * 3 + 20) * 0.16 + 56 + 5.6
    error_message = "부하 테스트 구성의 시간당 요금 계산이 틀렸다"
  }
}

run "load_spec_upsizes_only_the_load_generator" {
  command = apply

  variables {
    stage     = "main"
    load_test = true
    load_spec = "s8-g3"
  }

  assert {
    condition     = ncloud_server.server["load-1"].server_spec_code == "s8-g3"
    error_message = "load_spec은 load-1의 사양을 바꿔야 한다"
  }

  assert {
    condition     = alltrue([for name, s in ncloud_server.server : s.server_spec_code != "s8-g3" if name != "load-1"])
    error_message = "load_spec은 load-1 말고는 바꾸면 안 된다"
  }

  assert {
    condition     = output.estimated_hourly_cost_krw == 237 * 3 + 481 + 115 * 4 + (30 + 20 * 3 + 50 * 3 + 20) * 0.16 + 56 + 5.6
    error_message = "발생기를 키운 구성의 시간당 요금 계산이 틀렸다"
  }
}

run "disk_gb_enlarges_only_the_named_servers" {
  command = apply

  variables {
    stage     = "main"
    load_test = true
    load_spec = "s8-g3"
    disk_gb   = { db-1 = 1000, db-2 = 1000 }
  }

  assert {
    condition = (
      ncloud_server.server["db-1"].base_block_storage_size == 1000
      && ncloud_server.server["db-2"].base_block_storage_size == 1000
      && ncloud_server.server["mid-1"].base_block_storage_size == 50
    )
    error_message = "disk_gb는 이름을 준 서버의 디스크만 키워야 한다"
  }

  assert {
    condition     = output.estimated_hourly_cost_krw == 237 * 3 + 481 + 115 * 4 + (30 + 20 * 3 + 1000 * 2 + 50 + 20) * 0.16 + 56 + 5.6
    error_message = "디스크를 키운 구성의 시간당 요금 계산이 틀렸다"
  }
}

run "only_edge_is_reachable_from_internet" {
  command = apply

  variables {
    stage = "rehearsal"
  }

  assert {
    condition     = ncloud_network_interface.server["edge-1"].subnet_no == ncloud_subnet.public.id
    error_message = "edge-1은 공개 서브넷에 있어야 한다"
  }

  assert {
    condition = alltrue([
      for name, nic in ncloud_network_interface.server :
      nic.subnet_no == ncloud_subnet.private.id && nic.access_control_groups == toset([ncloud_access_control_group.private.id])
      if name != "edge-1"
    ])
    error_message = "edge-1 외의 서버는 사설 서브넷과 사설 ACG에 있어야 한다"
  }

  assert {
    condition     = ncloud_public_ip.edge.server_instance_no == ncloud_server.server["edge-1"].instance_no
    error_message = "공인 IP는 edge-1에만 붙어야 한다"
  }

  assert {
    condition = alltrue([
      for rule in ncloud_access_control_group_rule.private.inbound :
      rule.ip_block != "0.0.0.0/0"
    ])
    error_message = "사설 ACG는 인터넷에서 들어오는 규칙을 가지면 안 된다"
  }

  assert {
    condition = alltrue([
      for rule in ncloud_access_control_group_rule.edge.inbound :
      contains(["80", "443"], rule.port_range) if rule.ip_block == "0.0.0.0/0"
    ])
    error_message = "edge ACG가 인터넷에 여는 포트는 80과 443뿐이어야 한다 (Prometheus, Loki는 VPC 안에서만)"
  }

  assert {
    condition     = ncloud_route.private_default.target_type == "NATGW" && ncloud_route.private_default.destination_cidr_block == "0.0.0.0/0"
    error_message = "사설 서브넷의 기본 경로는 NAT Gateway여야 한다"
  }
}

run "ssh_to_private_servers_goes_through_edge" {
  command = apply

  variables {
    stage = "rehearsal"
  }

  assert {
    condition     = strcontains(output.ssh_config, "Host db-1\n  HostName 10.10.1.21\n  User root\n  ProxyJump edge-1")
    error_message = "사설 서버의 SSH 설정은 edge-1을 거쳐야 한다"
  }

  assert {
    condition     = strcontains(ncloud_init_script.bootstrap.content, "NotARealKeyOnlyForTerraformTests")
    error_message = "init script에 SSH 공개 키가 들어가야 한다"
  }
}

run "without_tailscale_edge_uses_public_ip" {
  command = apply

  variables {
    stage = "rehearsal"
  }

  assert {
    condition     = length(ncloud_init_script.edge) == 0
    error_message = "Tailscale 키가 없으면 edge 전용 init 스크립트를 만들지 않는다"
  }

  assert {
    condition     = strcontains(output.ssh_config, "HostName ${ncloud_public_ip.edge.public_ip}") && !strcontains(output.ssh_config, "edge-1-public")
    error_message = "Tailscale 키가 없으면 edge-1에는 공인 IP로 들어간다"
  }
}

run "tailscale_joins_only_edge" {
  command = apply

  variables {
    stage              = "rehearsal"
    tailscale_auth_key = "tskey-auth-kTEST-0000000000"
  }

  assert {
    condition     = ncloud_server.server["edge-1"].init_script_no == ncloud_init_script.edge[0].id
    error_message = "edge-1만 Tailscale이 들어간 init 스크립트를 쓴다"
  }

  assert {
    condition = alltrue([
      for name, s in ncloud_server.server : s.init_script_no == ncloud_init_script.bootstrap.id if name != "edge-1"
    ])
    error_message = "사설 서버는 Tailscale 없는 공통 init 스크립트를 쓴다"
  }

  assert {
    condition = (
      strcontains(nonsensitive(ncloud_init_script.edge[0].content), "tailscale up --auth-key='tskey-auth-kTEST-0000000000' --hostname='serial-edge-1'")
      && !strcontains(nonsensitive(ncloud_init_script.bootstrap.content), "tskey-")
    )
    error_message = "인증 키는 edge 전용 init 스크립트에만 들어가야 한다"
  }

  assert {
    condition     = can(regex("^[[:ascii:]]*$", nonsensitive(ncloud_init_script.edge[0].content)))
    error_message = "edge 전용 init 스크립트도 ASCII여야 한다(returnCode 908)"
  }

  assert {
    condition     = strcontains(output.ssh_config, "HostName serial-edge-1") && strcontains(output.ssh_config, "Host edge-1-public")
    error_message = "Tailscale을 쓰면 edge-1은 Tailscale 이름으로, 공인 IP는 edge-1-public으로 들어간다"
  }
}

run "rejects_malformed_tailscale_key" {
  command = plan

  variables {
    stage              = "rehearsal"
    tailscale_auth_key = "not-a-key"
  }

  expect_failures = [var.tailscale_auth_key]
}

run "rejects_ssh_open_to_everyone" {
  command = plan

  variables {
    stage       = "rehearsal"
    admin_cidrs = ["0.0.0.0/0"]
  }

  expect_failures = [var.admin_cidrs]
}

run "rejects_unknown_stage" {
  command = plan

  variables {
    stage = "prod"
  }

  expect_failures = [var.stage]
}

run "kafka_cluster_adds_three_brokers" {
  command = apply

  variables {
    stage         = "main"
    load_test     = true
    kafka_cluster = true
  }

  assert {
    condition     = length(ncloud_server.server) == 11
    error_message = "Kafka 실험 때는 브로커 3대가 더해져 11대여야 한다"
  }

  assert {
    condition = alltrue([for name in ["kafka-1", "kafka-2", "kafka-3"] :
    ncloud_server.server[name].server_spec_code == "c2-g3" && ncloud_network_interface.server[name].private_ip == local.servers[name].ip])
    error_message = "브로커는 c2-g3이고 정해 둔 사설 IP(10.10.1.51 ~ 53)를 써야 한다"
  }

  assert {
    condition     = output.estimated_hourly_cost_krw == 237 * 4 + 115 * 4 + 92 * 3 + (30 + 20 * 4 + 50 * 3 + 30 * 3) * 0.16 + 56 + 5.6
    error_message = "Kafka 실험을 포함한 시간당 요금 계산이 틀렸다"
  }
}
