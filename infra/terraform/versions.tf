terraform {
  required_version = ">= 1.6"

  required_providers {
    ncloud = {
      source  = "NaverCloudPlatform/ncloud"
      version = "~> 4.0.7"
    }
  }
}

# 액세스 키는 환경 변수 NCLOUD_ACCESS_KEY, NCLOUD_SECRET_KEY로만 넣는다.
provider "ncloud" {
  region      = var.region
  support_vpc = true
}
