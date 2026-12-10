package com.bluebear360.pressed

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import java.io.File

/** Swipeable pictures of the finished PDF's pages. */
class PreviewAdapter(
    private val file: File,
    private val pageCount: Int,
    private val thumbs: ThumbLoader,
    private val sizePx: Int,
) : RecyclerView.Adapter<PreviewAdapter.Holder>() {

    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val image: ImageView = view.findViewById(R.id.image)
        val number: TextView = view.findViewById(R.id.number)
    }

    override fun getItemCount() = pageCount

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_preview, parent, false))

    override fun onBindViewHolder(holder: Holder, position: Int) {
        holder.number.text = "${position + 1} / $pageCount"
        holder.image.contentDescription = "Page ${position + 1} of $pageCount"
        thumbs.loadPdfPage(file, position, holder.image, sizePx)
    }
}
