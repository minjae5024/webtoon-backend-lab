variable "stage" {
  description = "rehearsal: 작은 사양으로 구성 확인, main: 측정 사양"
  type        = string

  validation {
    condition     = contains(["rehearsal", "main"], var.stage)
    error_message = "stage는 rehearsal 또는 main이어야 한다."
  }
}

variable "load_test" {
  description = "부하 테스트용 서버(app-2, app-3, load-1)를 함께 만든다"
  type        = bool
  default     = false
}

variable "load_spec" {
  description = "부하 발생기(load-1)의 사양. 비우면 servers.tf의 값(s4-g3). 바꾸면 Terraform이 load-1을 멈추고 사양을 바꾼 뒤 다시 켠다. 서버, 디스크, IP, 호스트 키는 그대로다"
  type        = string
  default     = null

  validation {
    condition     = var.load_spec == null || contains(["s4-g3", "s8-g3"], coalesce(var.load_spec, "s4-g3"))
    error_message = "load_spec은 s4-g3 또는 s8-g3이어야 한다(cost.tf에 요금이 있는 사양)."
  }
}

variable "disk_gb" {
  description = "서버별 부팅 디스크 크기(GB)를 servers.tf보다 키운다. 예: { db-1 = 1000, db-2 = 1000 }. SSD(CB1)의 기준 성능은 GB당 3 IOPS(최소 100)라 디스크를 키우면 IOPS가 는다. 줄일 수는 없다. 바꾸면 Terraform이 그 서버를 멈추고 디스크를 키운 뒤 다시 켠다"
  type        = map(number)
  default     = {}
}

variable "kafka_cluster" {
  description = "실험 G1용 Kafka 브로커 3대(kafka-1 ~ kafka-3)를 함께 만든다"
  type        = bool
  default     = false
}

variable "admin_cidrs" {
  description = "edge-1에 SSH로 들어올 수 있는 주소 대역 (예: [\"203.0.113.10/32\"])"
  type        = list(string)

  validation {
    condition     = length(var.admin_cidrs) > 0 && !contains(var.admin_cidrs, "0.0.0.0/0")
    error_message = "admin_cidrs에는 접속할 PC의 공인 IP 대역을 넣는다. 0.0.0.0/0은 허용하지 않는다."
  }
}

variable "ssh_public_key_path" {
  description = "서버의 root 계정에 등록할 SSH 공개 키 파일 경로"
  type        = string
  default     = "~/.ssh/id_ed25519.pub"
}

variable "region" {
  type    = string
  default = "KR"
}

variable "zone" {
  type    = string
  default = "KR-2"
}

variable "name_prefix" {
  description = "리소스 이름 앞에 붙이는 값. 소문자, 숫자, 하이픈만 쓴다"
  type        = string
  default     = "serial"
}

variable "server_image_name" {
  description = "KVM 서버 이미지 이름. 콘솔의 서버 이미지 목록과 같은 이름을 쓴다"
  type        = string
  default     = "ubuntu-24.04-base"
}

variable "server_image_number" {
  description = "서버 이미지 번호를 직접 지정한다. 비워 두면 server_image_name으로 찾는다"
  type        = string
  default     = null
}

variable "tailscale_auth_key" {
  description = "edge-1을 관리자의 Tailscale 네트워크에 넣을 인증 키. 한 번만 쓰는 임시(ephemeral) 키를 쓴다. 비워 두면 공인 IP로만 SSH 한다. TF_VAR_tailscale_auth_key 환경 변수로만 넣는다"
  type        = string
  default     = null
  sensitive   = true

  validation {
    condition     = var.tailscale_auth_key == null || can(regex("^tskey-auth-[A-Za-z0-9-]+$", var.tailscale_auth_key))
    error_message = "Tailscale 인증 키는 tskey-auth-로 시작한다."
  }
}

variable "tailscale_hostname" {
  description = "Tailscale 네트워크에서 쓸 edge-1의 이름. ssh_config에서 edge-1의 HostName이 된다(MagicDNS)"
  type        = string
  default     = "serial-edge-1"
}

