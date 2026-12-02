package com.nansogong.service;

import com.nansogong.model.Store;
import com.nansogong.repository.StoreRepository;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class StoreClosedDaysTest {
    private final StoreRepository stores = mock(StoreRepository.class);
    private final StoreService service = new StoreService(stores);

    @Test
    void noStoresReturnsAnEmptyMapWithoutAnOwnerLookup() {
        when(stores.findAll()).thenReturn(List.of());

        assertThat(service.closedDaysByStore()).isEmpty();

        verify(stores).findAll();
        verifyNoMoreInteractions(stores);
    }

    @Test
    void missingAndEmptyClosedDaysKeepTheStoreInTheResult() {
        Store unset = store(1L, null);
        Store empty = store(2L, List.of());
        Store closed = store(3L, List.of("sun", "mon"));
        when(stores.findAll()).thenReturn(List.of(unset, empty, closed));

        assertThat(service.closedDaysByStore()).containsOnlyKeys(1L, 2L, 3L)
                .containsEntry(1L, List.of())
                .containsEntry(2L, List.of())
                .containsEntry(3L, List.of("sun", "mon"));
    }

    @Test
    void nullElementsAreSkippedWithoutChangingStoredValuesOrOtherStores() {
        List<String> days = Arrays.asList("sun", null, "MON");
        Store mixed = store(1L, days);
        Store onlyNulls = store(2L, Arrays.asList(null, null));
        Store other = store(3L, List.of("fri"));
        when(stores.findAll()).thenReturn(List.of(mixed, onlyNulls, other));

        assertThat(service.closedDaysByStore())
                .containsEntry(1L, List.of("sun", "MON"))
                .containsEntry(2L, List.of())
                .containsEntry(3L, List.of("fri"));
        assertThat(days).containsExactly("sun", null, "MON");
    }

    @Test
    void returnedValuesDoNotExposeTheEntitysMutableList() {
        List<String> days = new ArrayList<>(List.of("sat"));
        Store store = store(1L, days);
        when(stores.findAll()).thenReturn(List.of(store));

        var result = service.closedDaysByStore();
        days.add("sun");

        assertThat(result.get(1L)).containsExactly("sat");
        assertThatThrownBy(() -> result.get(1L).add("mon")).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(result::clear).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void aDatabaseFailureIsNotReportedAsNoStoresOrNoClosedDays() {
        var failure = new DataAccessResourceFailureException("test database unavailable");
        when(stores.findAll()).thenThrow(failure);

        assertThatThrownBy(service::closedDaysByStore).isSameAs(failure);
    }

    private Store store(Long id, List<String> days) {
        Store store = mock(Store.class);
        when(store.getId()).thenReturn(id);
        when(store.getClosedDays()).thenReturn(days);
        return store;
    }
}
