package com.dbsealedsets.secrets;

import io.quarkus.hibernate.orm.panache.PanacheQuery;
import io.quarkus.hibernate.orm.panache.PanacheRepository;
import io.quarkus.panache.common.Page;
import io.quarkus.panache.common.Sort;
import jakarta.enterprise.context.ApplicationScoped;

@ApplicationScoped
public class OwnerRepository implements PanacheRepository<Owner> {

    /** Newest owners first; paging is applied here so no caller can concatenate SQL. */
    public PanacheQuery<Owner> findAllPaged(int page, int size) {
        return findAll(Sort.by("createdAt").descending()).page(Page.of(page, size));
    }
}
