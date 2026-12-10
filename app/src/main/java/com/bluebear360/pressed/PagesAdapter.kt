package com.bluebear360.pressed

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import java.util.Collections

/** The grid of pages. Long-press and drag to reorder; rotate and delete per page. */
class PagesAdapter(
    private val entries: MutableList<PageEntry>,
    private val thumbs: ThumbLoader,
    private val thumbSizePx: Int,
    private val onChanged: () -> Unit,
) : RecyclerView.Adapter<PagesAdapter.Holder>() {

    /** True once the person has moved a page themselves. */
    var reordered = false
        private set

    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val thumb: ImageView = view.findViewById(R.id.thumb)
        val number: TextView = view.findViewById(R.id.number)
        val kind: TextView = view.findViewById(R.id.kind)
        val name: TextView = view.findViewById(R.id.name)
        val rotate: ImageButton = view.findViewById(R.id.rotate)
        val delete: ImageButton = view.findViewById(R.id.delete)
        val actionIds = ArrayList<Int>()
    }

    init {
        setHasStableIds(true)
    }

    override fun getItemId(position: Int) = entries[position].id

    override fun getItemCount() = entries.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_page, parent, false))

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val entry = entries[position]
        holder.number.text = (position + 1).toString()
        holder.name.text = entry.label
        holder.thumb.rotation = entry.rotation.toFloat()

        when (entry) {
            is PageEntry.Photo -> {
                holder.kind.visibility = View.GONE
                thumbs.loadPhoto(entry.uri, holder.thumb, thumbSizePx)
            }
            is PageEntry.PdfPage -> {
                holder.kind.visibility = View.GONE
                thumbs.loadPdfPage(entry.file, entry.pageIndex, holder.thumb, thumbSizePx)
            }
            is PageEntry.Text -> {
                holder.kind.visibility = View.VISIBLE
                holder.kind.text = "TEXT"
                holder.thumb.tag = null
                holder.thumb.setImageDrawable(null)
            }
        }

        holder.rotate.visibility = if (entry.canRotate) View.VISIBLE else View.INVISIBLE
        holder.delete.isEnabled = entries.size > 1
        holder.delete.alpha = if (entries.size > 1) 1f else 0.3f
        holder.rotate.contentDescription = "Rotate page ${position + 1}"
        holder.delete.contentDescription = "Remove page ${position + 1}"
        holder.itemView.contentDescription = "Page ${position + 1}: ${entry.label}"

        holder.rotate.setOnClickListener {
            val pos = holder.bindingAdapterPosition
            if (pos == RecyclerView.NO_POSITION) return@setOnClickListener
            entries[pos].rotation = PdfMaker.normalize(entries[pos].rotation + 90)
            notifyItemChanged(pos)
            onChanged()
        }
        holder.delete.setOnClickListener {
            val pos = holder.bindingAdapterPosition
            if (pos == RecyclerView.NO_POSITION || entries.size <= 1) return@setOnClickListener
            entries.removeAt(pos)
            notifyItemRemoved(pos)
            notifyItemRangeChanged(0, entries.size)
            onChanged()
        }

        // Screen reader users can't drag, so offer "move" actions instead.
        holder.actionIds.forEach { ViewCompat.removeAccessibilityAction(holder.itemView, it) }
        holder.actionIds.clear()
        if (position > 0) {
            holder.actionIds.add(ViewCompat.addAccessibilityAction(holder.itemView, "Move earlier") { _, _ ->
                moveBy(holder, -1)
            })
        }
        if (position < entries.size - 1) {
            holder.actionIds.add(ViewCompat.addAccessibilityAction(holder.itemView, "Move later") { _, _ ->
                moveBy(holder, 1)
            })
        }
    }

    private fun moveBy(holder: Holder, delta: Int): Boolean {
        val from = holder.bindingAdapterPosition
        val to = from + delta
        if (from == RecyclerView.NO_POSITION || to !in entries.indices) return false
        move(from, to)
        renumber()
        return true
    }

    fun move(from: Int, to: Int) {
        if (from < to) {
            for (i in from until to) Collections.swap(entries, i, i + 1)
        } else {
            for (i in from downTo to + 1) Collections.swap(entries, i, i - 1)
        }
        reordered = true
        notifyItemMoved(from, to)
    }

    fun renumber() {
        notifyItemRangeChanged(0, entries.size)
        onChanged()
    }

    fun sortByName() {
        entries.sortWith(Comparator { a, b ->
            val c = naturalCompare(a.name, b.name)
            if (c != 0) c else pageIndex(a) - pageIndex(b)
        })
        reordered = true
        notifyDataSetChanged()
        onChanged()
    }

    fun reverse() {
        entries.reverse()
        reordered = true
        notifyDataSetChanged()
        onChanged()
    }

    private fun pageIndex(e: PageEntry) = (e as? PageEntry.PdfPage)?.pageIndex ?: 0

    /** Long-press a page, then drag it. */
    fun attachDrag(recycler: RecyclerView) {
        val callback = object : ItemTouchHelper.SimpleCallback(
            ItemTouchHelper.UP or ItemTouchHelper.DOWN or ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT,
            0,
        ) {
            override fun onMove(rv: RecyclerView, vh: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder): Boolean {
                val from = vh.bindingAdapterPosition
                val to = target.bindingAdapterPosition
                if (from == RecyclerView.NO_POSITION || to == RecyclerView.NO_POSITION) return false
                move(from, to)
                return true
            }

            override fun onSwiped(vh: RecyclerView.ViewHolder, direction: Int) {}

            override fun onSelectedChanged(vh: RecyclerView.ViewHolder?, actionState: Int) {
                super.onSelectedChanged(vh, actionState)
                if (actionState == ItemTouchHelper.ACTION_STATE_DRAG) {
                    vh?.itemView?.animate()?.scaleX(1.06f)?.scaleY(1.06f)?.setDuration(120)?.start()
                }
            }

            override fun clearView(rv: RecyclerView, vh: RecyclerView.ViewHolder) {
                super.clearView(rv, vh)
                vh.itemView.animate().scaleX(1f).scaleY(1f).setDuration(120).start()
                rv.post { renumber() }
            }
        }
        ItemTouchHelper(callback).attachToRecyclerView(recycler)
    }
}
