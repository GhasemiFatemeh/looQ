package com.restroom.queue.restroom;

import jakarta.persistence.LockModeType;
import java.util.List;
import org.springframework.data.jpa.repository.*;

public interface RestroomRepository extends JpaRepository<Restroom, Long> {
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select r from Restroom r order by r.id")
  List<Restroom> lockAll();
}
