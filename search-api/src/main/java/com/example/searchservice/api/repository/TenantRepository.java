package com.example.searchservice.api.repository;

import com.example.searchservice.common.entity.Tenant;
import org.springframework.data.jpa.repository.JpaRepository;

public interface TenantRepository extends JpaRepository<Tenant, String> {
}
