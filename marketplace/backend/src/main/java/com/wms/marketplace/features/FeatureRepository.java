package com.wms.marketplace.features;

import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

interface FeatureRepository extends JpaRepository<Feature, UUID> {

    List<Feature> findAllByOrderByAreaAscNameAsc();
}
