/*
 * Copyright (C) 2026 The MegaMek Team. All Rights Reserved.
 *
 * This file is part of MekHQ.
 *
 * MekHQ is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License (GPL),
 * version 3 or (at your option) any later version,
 * as published by the Free Software Foundation.
 *
 * MekHQ is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty
 * of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * A copy of the GPL should have been included with this project;
 * if not, see <https://www.gnu.org/licenses/>.
 *
 * NOTICE: The MegaMek organization is a non-profit group of volunteers
 * creating free software for the BattleTech community.
 *
 * MechWarrior, BattleMech, `Mech and AeroTech are registered trademarks
 * of The Topps Company, Inc. All Rights Reserved.
 *
 * Catalyst Game Labs and the Catalyst Game Labs logo are trademarks of
 * InMediaRes Productions, LLC.
 *
 * MechWarrior Copyright Microsoft Corporation. MekHQ was created under
 * Microsoft's "Game Content Usage Rules"
 * <https://www.xbox.com/en-US/developers/rules> and it is not endorsed by or
 * affiliated with Microsoft.
 */
package mekhq.gui.dialog;

import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.GridLayout;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.event.WindowListener;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.time.Clock;
import java.util.Arrays;
import java.util.UUID;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPasswordField;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.Timer;

import mekhq.campaign.multiplayer.CampaignSession;
import mekhq.campaign.multiplayer.CampaignSessionServer;
import mekhq.campaign.multiplayer.MekHQCampaignAccess;
import mekhq.gui.CampaignGUI;

/**
 * The local host alone can approve guests and purchase proposals. Closing this dialog ends the session;
 * campaign deactivation also closes it. The guest-facing transport has no approval/mutation endpoint.
 */
public final class SharedCampaignDialog extends JDialog implements AutoCloseable {
    private final CampaignGUI gui;
    private final CampaignSession session;
    private final CampaignSessionServer server;
    private final DefaultListModel<CampaignSession.Guest> guests = new DefaultListModel<>();
    private final DefaultListModel<CampaignSession.Proposal> proposals = new DefaultListModel<>();
    private final JList<CampaignSession.Guest> guestList = new JList<>(guests);
    private final JList<CampaignSession.Proposal> proposalList = new JList<>(proposals);
    private final Timer timer;
    private final WindowListener ownerListener;
    private boolean closed;

    /** Prompt for an explicitly configured TLS listener; never expose an insecure fallback. */
    public static SharedCampaignDialog open(CampaignGUI gui) {
        JTextField bind = new JTextField("127.0.0.1");
        JTextField port = new JTextField("8443");
        JTextField keyStore = new JTextField();
        JPasswordField keyPassword = new JPasswordField();
        JPasswordField joinPassword = new JPasswordField();
        JButton browse = new JButton("Browse…");
        browse.addActionListener(event -> {
            JFileChooser chooser = new JFileChooser();
            if (chooser.showOpenDialog(gui.getFrame()) == JFileChooser.APPROVE_OPTION) {
                keyStore.setText(chooser.getSelectedFile().getAbsolutePath());
            }
        });
        JPanel keyRow = new JPanel(new BorderLayout());
        keyRow.add(keyStore, BorderLayout.CENTER);
        keyRow.add(browse, BorderLayout.EAST);
        JPanel form = new JPanel(new GridLayout(0, 2, 6, 6));
        form.add(new JLabel("Bind address"));
        form.add(bind);
        form.add(new JLabel("HTTPS port"));
        form.add(port);
        form.add(new JLabel("TLS PKCS#12 keystore"));
        form.add(keyRow);
        form.add(new JLabel("Keystore password"));
        form.add(keyPassword);
        form.add(new JLabel("Join password (12+ characters)"));
        form.add(joinPassword);

        if (JOptionPane.showConfirmDialog(gui.getFrame(), form, "Host shared campaign (HTTPS)",
              JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE) != JOptionPane.OK_OPTION) {
            return null;
        }
        char[] key = keyPassword.getPassword();
        char[] join = joinPassword.getPassword();
        try {
            String address = bind.getText().strip();
            if (address.isBlank() || address.equals("0.0.0.0") || address.equals("::")) {
                throw new IllegalArgumentException("Select a specific local interface, not all interfaces.");
            }
            var socket = new InetSocketAddress(address, Integer.parseInt(port.getText().strip()));
            if (socket.isUnresolved() || socket.getAddress().isAnyLocalAddress()) {
                throw new IllegalArgumentException("Choose a valid, specific local interface.");
            }
            CampaignSession session = new CampaignSession(new MekHQCampaignAccess(gui.getCampaign()), Clock.systemUTC());
            CampaignSessionServer server = new CampaignSessionServer(session, socket, Path.of(keyStore.getText()), key, join);
            try {
                return new SharedCampaignDialog(gui, session, server, address);
            } catch (RuntimeException ex) {
                server.close();
                throw ex;
            }
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(gui.getFrame(), "Unable to start shared campaign: " + ex.getMessage(),
                  "Shared campaign", JOptionPane.ERROR_MESSAGE);
            return null;
        } finally {
            Arrays.fill(key, '\0');
            Arrays.fill(join, '\0');
            keyPassword.setText("");
            joinPassword.setText("");
        }
    }

    private SharedCampaignDialog(CampaignGUI gui, CampaignSession session, CampaignSessionServer server, String address) {
        super(gui.getFrame(), "Shared campaign — host", false);
        this.gui = gui;
        this.session = session;
        this.server = server;
        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent event) {
                close();
            }
        });
        // The parent frame can be disposed when the host loads a different campaign.
        ownerListener = new WindowAdapter() {
            @Override
            public void windowClosed(WindowEvent event) {
                close();
            }
        };
        gui.getFrame().addWindowListener(ownerListener);

        String url = "https://" + (address.contains(":") ? "[" + address + "]" : address)
              + ":" + server.address().getPort() + "/";
        JTextField invite = new JTextField(url);
        invite.setEditable(false);
        JPanel top = new JPanel(new BorderLayout(4, 4));
        top.add(new JLabel("Invite URL (share the password separately)"), BorderLayout.NORTH);
        top.add(invite, BorderLayout.CENTER);

        guestList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        guestList.setCellRenderer((list, guest, index, selected, focus) -> {
            JLabel label = new JLabel();
            label.putClientProperty("html.disable", Boolean.TRUE);
            label.setText(guest.name() + " — " + (!guest.approved() ? "Awaiting approval"
                  : guest.canSuggest() ? "View + propose purchases" : "Read only"));
            label.setOpaque(true);
            label.setBackground(selected ? list.getSelectionBackground() : list.getBackground());
            label.setForeground(selected ? list.getSelectionForeground() : list.getForeground());
            return label;
        });
        proposalList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        proposalList.setCellRenderer((list, proposal, index, selected, focus) -> {
            JLabel label = new JLabel();
            label.putClientProperty("html.disable", Boolean.TRUE);
            label.setText(proposal.guestName() + ": " + proposal.offer().name()
                  + " — " + proposal.offer().price() + " — " + proposal.status());
            label.setOpaque(true);
            label.setBackground(selected ? list.getSelectionBackground() : list.getBackground());
            label.setForeground(selected ? list.getSelectionForeground() : list.getForeground());
            return label;
        });

        JPanel guestPanel = new JPanel(new BorderLayout());
        guestPanel.add(new JLabel("Guests"), BorderLayout.NORTH);
        guestPanel.add(new JScrollPane(guestList), BorderLayout.CENTER);
        JPanel guestButtons = new JPanel(new FlowLayout());
        JButton grant = new JButton("View + propose");
        grant.addActionListener(event -> authorize(true));
        JButton readOnly = new JButton("Read only");
        readOnly.addActionListener(event -> authorize(false));
        JButton revoke = new JButton("Revoke");
        revoke.addActionListener(event -> {
            var guest = guestList.getSelectedValue();
            if (guest != null) {
                session.revoke(guest.id());
                refresh();
            }
        });
        guestButtons.add(grant);
        guestButtons.add(readOnly);
        guestButtons.add(revoke);
        guestPanel.add(guestButtons, BorderLayout.SOUTH);

        JPanel proposalPanel = new JPanel(new BorderLayout());
        proposalPanel.add(new JLabel("Purchase proposals"), BorderLayout.NORTH);
        proposalPanel.add(new JScrollPane(proposalList), BorderLayout.CENTER);
        JPanel proposalButtons = new JPanel(new FlowLayout());
        JButton approve = new JButton("Approve purchase");
        approve.addActionListener(event -> decide(true));
        JButton reject = new JButton("Reject");
        reject.addActionListener(event -> decide(false));
        proposalButtons.add(approve);
        proposalButtons.add(reject);
        proposalPanel.add(proposalButtons, BorderLayout.SOUTH);

        JButton end = new JButton("End session");
        end.addActionListener(event -> close());
        add(top, BorderLayout.NORTH);
        add(new JSplitPane(JSplitPane.VERTICAL_SPLIT, guestPanel, proposalPanel), BorderLayout.CENTER);
        add(end, BorderLayout.SOUTH);
        setSize(800, 520);
        setLocationRelativeTo(gui.getFrame());
        timer = new Timer(1000, event -> refresh());
        timer.start();
        refresh();
    }

    private void authorize(boolean canSuggest) {
        var guest = guestList.getSelectedValue();
        if (guest != null) {
            session.authorize(guest.id(), canSuggest);
            refresh();
        }
    }

    private void decide(boolean approved) {
        var proposal = proposalList.getSelectedValue();
        if (proposal == null || proposal.status() != CampaignSession.Status.PENDING) {
            return;
        }
        if (approved && JOptionPane.showConfirmDialog(this, "Process " + proposal.offer().name()
              + " for " + proposal.offer().price() + " via the existing unit market?\n"
              + "Normal acquisition and delivery rules apply.", "Approve purchase", JOptionPane.YES_NO_OPTION)
              != JOptionPane.YES_OPTION) {
            return;
        }
        try {
            CampaignSession.Status result = session.decide(proposal.id(), approved);
            if (approved) {
                gui.refreshAllTabs();
                JOptionPane.showMessageDialog(this, "Proposal result: " + result
                      + "\nApproved means processed by the market, not necessarily delivered.");
            }
        } catch (RuntimeException ex) {
            JOptionPane.showMessageDialog(this, "Purchase processing failed. Check the campaign ledger before retrying.",
                  "Shared campaign", JOptionPane.ERROR_MESSAGE);
        }
        refresh();
    }

    private void refresh() {
        UUID guestId = guestList.getSelectedValue() == null ? null : guestList.getSelectedValue().id();
        UUID proposalId = proposalList.getSelectedValue() == null ? null : proposalList.getSelectedValue().id();
        guests.clear();
        for (var guest : session.guests()) {
            guests.addElement(guest);
            if (guest.id().equals(guestId)) {
                guestList.setSelectedIndex(guests.size() - 1);
            }
        }
        proposals.clear();
        for (var proposal : session.proposals()) {
            proposals.addElement(proposal);
            if (proposal.id().equals(proposalId)) {
                proposalList.setSelectedIndex(proposals.size() - 1);
            }
        }
    }

    public boolean isClosed() {
        return closed;
    }

    @Override
    public void close() {
        if (!closed) {
            closed = true;
            timer.stop();
            gui.getFrame().removeWindowListener(ownerListener);
            server.close();
            dispose();
        }
    }
}
