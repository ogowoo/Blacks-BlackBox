package com.onebitmonochrome.blacksbbox.view.fake

import android.view.View
import android.view.ViewGroup
import cbfg.rvadapter.RVHolder
import cbfg.rvadapter.RVHolderFactory
import top.niunaijun.blackbox.fake.frameworks.BLocationManager
import com.onebitmonochrome.blacksbbox.R
import com.onebitmonochrome.blacksbbox.bean.FakeLocationBean
import com.onebitmonochrome.blacksbbox.databinding.ItemFakeBinding
import com.onebitmonochrome.blacksbbox.util.getString



class FakeLocationAdapter : RVHolderFactory() {

    override fun createViewHolder(parent: ViewGroup?, viewType: Int, item: Any): RVHolder<out Any> {
        return FakeLocationVH(inflate(R.layout.item_fake,parent))
    }

    class FakeLocationVH(itemView:View):RVHolder<FakeLocationBean>(itemView){

        private val binding = ItemFakeBinding.bind(itemView)

        override fun setContent(item: FakeLocationBean, isSelected: Boolean, payload: Any?) {
            binding.icon.setImageDrawable(item.icon)
            binding.name.text = item.name
            val loc = item.fakeLocation
            binding.fakeLocation.text = when (item.fakeLocationPattern) {
                BLocationManager.OWN_MODE ->
                    if (loc != null) String.format(
                        getString(R.string.fake_app_status_own), loc.latitude.toString(), loc.longitude.toString()
                    ) else getString(R.string.fake_app_status_own_empty)
                BLocationManager.DISABLED_MODE -> getString(R.string.fake_app_status_off)
                else -> {
                    val unified = BLocationManager.get().getUnifiedLocation(item.userID)
                    val on = BLocationManager.get().isUnifiedLocationEnabledForUser(item.userID)
                    if (on && unified != null && !unified.isEmpty) String.format(
                        getString(R.string.fake_app_status_global), unified.latitude.toString(), unified.longitude.toString()
                    ) else getString(R.string.fake_app_status_global_off)
                }
            }
            binding.cornerLabel.visibility =
                if (item.fakeLocationPattern == BLocationManager.OWN_MODE) View.VISIBLE else View.INVISIBLE

        }
    }
}