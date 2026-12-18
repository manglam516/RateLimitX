package com.ratelimitx.route;

import java.util.Optional;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.*;

interface RouteRepository extends JpaRepository<Route, Long> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<Route> findLockedById(long id);

    @Query("""
            select r from Route r where r.enabled = true and
            (:path = r.pathPrefix or locate(concat(r.pathPrefix, '/'), :path) = 1)
            order by length(r.pathPrefix) desc limit 1
            """)
    Optional<Route> match(String path);
}
