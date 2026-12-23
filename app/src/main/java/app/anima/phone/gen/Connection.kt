package app.anima.phone.gen

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

/** 지금 쓰는 인터넷 연결. [metered]면 쓴 만큼 요금이 나올 수 있다. */
enum class Connection(val metered: Boolean) {
    NONE(false), FREE(false), MOBILE(true), METERED_WIFI(true);

    companion object {
        fun now(context: Context): Connection {
            val manager = context.getSystemService(ConnectivityManager::class.java)
            val caps = manager.getNetworkCapabilities(manager.activeNetwork) ?: return NONE
            return when {
                !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) -> NONE
                // isActiveNetworkMetered와 같은 값이다. 그 함수는 연결이 없을 때도 true라 쓰지 않는다.
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) -> FREE
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> MOBILE
                else -> METERED_WIFI
            }
        }
    }
}
