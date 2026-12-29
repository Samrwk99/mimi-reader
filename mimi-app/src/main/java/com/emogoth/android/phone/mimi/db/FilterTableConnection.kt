package com.emogoth.android.phone.mimi.db

import com.emogoth.android.phone.mimi.db.dao.FilterAccess
import com.emogoth.android.phone.mimi.db.models.Filter
import io.reactivex.Single

object FilterTableConnection {
    @JvmStatic
    fun fetchFilter(): Single<List<Filter>> {
        return fetchFromEverySite { it.getAll() }
    }

    @JvmStatic
    fun fetchFilter(boardName: String, filterName: String): Single<Filter> {
        return SiteStorage.forBoard(boardName)?.filters()?.getFilter(boardName, filterName) ?: Single.just(Filter())
    }

    @JvmStatic
    fun fetchFiltersByBoard(boardName: String): Single<List<Filter>> {
        return SiteStorage.forBoard(boardName)?.filters()?.getFiltersByBoard(boardName) ?: Single.just(emptyList())
    }

    @JvmStatic
    fun fetchFiltersByName(filterName: String): Single<List<Filter>> {
        return fetchFromEverySite { it.getFiltersByName(filterName) }
    }

    private fun fetchFromEverySite(select: (FilterAccess) -> Single<List<Filter>>): Single<List<Filter>> {
        return DatabaseUtils.singleOnIo {
            val filters = ArrayList<Filter>()
            SiteStorage.onEach { filters += select(it.filters()).blockingGet() }
            filters
        }
    }

    @JvmStatic
    fun addFilter(filter: Filter): Single<Boolean> {
        return DatabaseUtils.singleOnIo {
            val filterDao = SiteStorage.forBoard(filter.boardName)?.filters() ?: return@singleOnIo false
            // Fails when another board already has a filter with this name.
            filterDao.insert(filter) != -1L || filterDao.update(filter) > 0
        }
    }

    @JvmStatic
    fun removeFilter(boardName: String, name: String): Single<Boolean> {
        return SiteStorage.forBoard(boardName)?.filters()?.removeFilter(boardName, name)?.map { value: Int -> value > 0 }
                ?: Single.just(false)
    }
}
