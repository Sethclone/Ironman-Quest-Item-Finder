package com.itemfinder;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.GridLayout;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.DefaultListCellRenderer;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.ListSelectionModel;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import net.runelite.client.ui.ColorScheme;
import net.runelite.client.ui.PluginPanel;
import net.runelite.client.ui.components.IconTextField;

class ItemFinderPanel extends PluginPanel
{
	private static final String DIARIES = "Achievement diaries";
	private static final String QUESTS = "Quests";
	private static final String ALL = "All";
	private static final List<String> TIERS = List.of("Easy", "Medium", "Hard", "Elite");

	private final ItemFinderPlugin plugin;
	private final Map<String, ItemData.Task> tasks;
	/** Diaries first (region, then tier), then quests alphabetically. */
	private final List<String> ordered;
	private Map<String, ItemData.Status> statuses = Collections.emptyMap();
	private String selected;
	private boolean refiltering;

	private final IconTextField search = new IconTextField();
	private final JComboBox<String> type = new JComboBox<>(new String[]{DIARIES, QUESTS, ALL});
	private final JCheckBox meetsReqs = new JCheckBox("Meets requirements");
	private final JCheckBox hideDone = new JCheckBox("Hide completed", true);
	private final DefaultListModel<String> model = new DefaultListModel<>();
	private final JList<String> list = new JList<>(model);
	private final JButton toggle = new JButton("Start route");
	private final JLabel next = new JLabel();
	private final JLabel reqs = new JLabel();
	private final JPanel rows = new JPanel(new GridLayout(0, 1, 0, 2));

	ItemFinderPanel(ItemFinderPlugin plugin, Map<String, ItemData.Task> tasks, String selected)
	{
		this.plugin = plugin;
		this.tasks = tasks;
		this.selected = selected;
		this.ordered = tasks.keySet().stream().sorted(Comparator
			.comparing((String n) -> !tasks.get(n).isDiary())
			.thenComparing(n -> tasks.get(n).isDiary() ? n.replaceAll(" (Easy|Medium|Hard|Elite) Diary$", "") : n)
			.thenComparing(ItemFinderPanel::tierIndex))
			.collect(Collectors.toList());
		if (selected != null && !tasks.get(selected).isDiary())
		{
			type.setSelectedItem(ALL);
		}

		setLayout(new BorderLayout(0, 8));
		setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));

		search.setIcon(IconTextField.Icon.SEARCH);
		search.setBackground(ColorScheme.DARKER_GRAY_COLOR); // without it the box is the panel's colour: invisible
		search.setHoverBackgroundColor(ColorScheme.DARK_GRAY_HOVER_COLOR);
		search.setToolTipText("Search diaries and quests");
		search.setPreferredSize(new Dimension(PANEL_WIDTH - 16, 30));
		search.getDocument().addDocumentListener(new DocumentListener()
		{
			@Override
			public void insertUpdate(DocumentEvent e)
			{
				refilter();
			}

			@Override
			public void removeUpdate(DocumentEvent e)
			{
				refilter();
			}

			@Override
			public void changedUpdate(DocumentEvent e)
			{
				refilter();
			}
		});
		type.addActionListener(e -> refilter());
		meetsReqs.addActionListener(e -> refilter());
		hideDone.addActionListener(e -> refilter());

		list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
		list.setCellRenderer(new DefaultListCellRenderer()
		{
			@Override
			public Component getListCellRendererComponent(JList<?> l, Object value, int index, boolean isSelected, boolean focus)
			{
				super.getListCellRendererComponent(l, value, index, isSelected, focus);
				ItemData.Status st = statuses.get(value);
				if (st != null && st.isDone())
				{
					setText("✔ " + value);
					setForeground(ColorScheme.PROGRESS_COMPLETE_COLOR);
				}
				else if (st != null && !st.getUnmet().isEmpty() && !isSelected)
				{
					setForeground(ColorScheme.LIGHT_GRAY_COLOR.darker());
				}
				return this;
			}
		});
		list.addListSelectionListener(e ->
		{
			String value = list.getSelectedValue();
			if (!refiltering && !e.getValueIsAdjusting() && value != null && !value.equals(this.selected))
			{
				this.selected = value;
				showRequirements();
				plugin.selectQuest(value);
			}
		});
		JScrollPane listScroll = new JScrollPane(list);
		listScroll.setPreferredSize(new Dimension(PANEL_WIDTH - 16, 170));

		toggle.addActionListener(e -> plugin.toggleRoute());

		JPanel filters = new JPanel(new GridLayout(0, 1, 0, 2));
		filters.add(type);
		filters.add(meetsReqs);
		filters.add(hideDone);

		JPanel picker = new JPanel(new BorderLayout(0, 4));
		picker.add(search, BorderLayout.NORTH);
		picker.add(filters, BorderLayout.CENTER);
		picker.add(listScroll, BorderLayout.SOUTH);

		JPanel top = new JPanel();
		top.setLayout(new BoxLayout(top, BoxLayout.Y_AXIS));
		for (Component c : new Component[]{picker, reqs, toggle, next})
		{
			((javax.swing.JComponent) c).setAlignmentX(LEFT_ALIGNMENT);
			top.add(c);
		}

		JLabel credit = new JLabel("<html>Item data: OSRS Wiki (CC BY-NC-SA 3.0); diary items: Quest Helper</html>");
		credit.setForeground(ColorScheme.LIGHT_GRAY_COLOR.darker());

		add(top, BorderLayout.NORTH);
		add(rows, BorderLayout.CENTER);
		add(credit, BorderLayout.SOUTH);
		refilter();
		showRequirements();
	}

	/** Call on the Swing thread. */
	void setStatuses(Map<String, ItemData.Status> statuses)
	{
		this.statuses = statuses;
		refilter();
		showRequirements();
	}

	/** Call on the Swing thread. */
	void show(ItemData.Plan plan, boolean active, String status, Map<String, Map<Integer, Integer>> where)
	{
		toggle.setText(active ? "Stop route" : "Start route");
		next.setText(status == null ? "" : "<html>" + escape(status) + "</html>");
		rows.removeAll();
		for (ItemData.Line l : plan.lines)
		{
			boolean done = l.getHave() >= l.getQty();
			JLabel row = new JLabel("<html>" + (done ? "&#10004; " : "&#10008; ") + escape(l.getName())
				+ " " + Math.min(l.getHave(), l.getQty()) + "/" + l.getQty()
				+ (l.isDuringQuest() && !done ? " <i>(during quest)</i>" : "") + "</html>");
			row.setForeground(done ? ColorScheme.PROGRESS_COMPLETE_COLOR : ColorScheme.PROGRESS_ERROR_COLOR);
			String from = where.entrySet().stream()
				.filter(e -> ItemData.count(l.getIds(), e.getValue()) > 0)
				.map(e -> e.getKey() + ": " + ItemData.count(l.getIds(), e.getValue()))
				.collect(Collectors.joining(", "));
			row.setToolTipText(from.isEmpty() ? "None owned" : from);
			rows.add(row);
		}
		for (String note : plan.notes)
		{
			JLabel row = new JLabel("<html>&bull; " + escape(note) + "</html>");
			row.setForeground(ColorScheme.LIGHT_GRAY_COLOR);
			rows.add(row);
		}
		revalidate();
		repaint();
	}

	private void refilter()
	{
		String q = search.getText().trim().toLowerCase();
		String kind = (String) type.getSelectedItem();
		refiltering = true;
		model.clear();
		for (String name : ordered)
		{
			ItemData.Task t = tasks.get(name);
			ItemData.Status st = statuses.get(name);
			if ((DIARIES.equals(kind) && !t.isDiary()) || (QUESTS.equals(kind) && t.isDiary())
				|| (!q.isEmpty() && !name.toLowerCase().contains(q))
				|| (st != null && hideDone.isSelected() && st.isDone())
				|| (st != null && meetsReqs.isSelected() && !st.getUnmet().isEmpty()))
			{
				continue;
			}
			model.addElement(name);
		}
		list.setSelectedValue(selected, true);
		refiltering = false;
	}

	private void showRequirements()
	{
		ItemData.Status st = statuses.get(selected);
		String head = "<html><b>" + escape(selected == null ? "" : selected) + "</b><br>";
		if (st == null)
		{
			reqs.setText(head + "Log in to check requirements.</html>");
			reqs.setForeground(ColorScheme.LIGHT_GRAY_COLOR);
		}
		else if (st.isDone())
		{
			reqs.setText(head + "Completed.</html>");
			reqs.setForeground(ColorScheme.PROGRESS_COMPLETE_COLOR);
		}
		else if (st.getUnmet().isEmpty())
		{
			reqs.setText(head + "Requirements met.</html>");
			reqs.setForeground(ColorScheme.PROGRESS_COMPLETE_COLOR);
		}
		else
		{
			reqs.setText(head + "Missing: " + escape(String.join(", ", st.getUnmet())) + "</html>");
			reqs.setForeground(ColorScheme.PROGRESS_ERROR_COLOR);
		}
	}

	private static int tierIndex(String name)
	{
		for (int i = 0; i < TIERS.size(); i++)
		{
			if (name.contains(" " + TIERS.get(i) + " "))
			{
				return i;
			}
		}
		return 0;
	}

	private static String escape(String s)
	{
		return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
	}
}
